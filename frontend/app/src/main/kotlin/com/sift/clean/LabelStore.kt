package com.sift.clean

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * On-phone cache: MediaStore id -> content hash, hash -> AI label (with the text the AI
 * read in the image), and hashes the user restored from trash (never moved again).
 * Documents: file path -> quick hash, and hash -> the AI's document label (kind, title, summary).
 */
class LabelStore private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "sift.db", null, 3) {

    class Label(val top: String, val caption: String, val scores: Map<String, Double>, val ocr: String = "")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE media (id INTEGER PRIMARY KEY, size INTEGER NOT NULL, modified INTEGER NOT NULL, hash TEXT NOT NULL)")
        db.execSQL("CREATE TABLE labels (hash TEXT PRIMARY KEY, top TEXT NOT NULL, caption TEXT NOT NULL, scores TEXT NOT NULL, model TEXT NOT NULL, updated INTEGER NOT NULL, ocr TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE kept (hash TEXT PRIMARY KEY, at INTEGER NOT NULL)")
        createDocTables(db)
    }

    private fun createDocTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS doc_files (path TEXT PRIMARY KEY, size INTEGER NOT NULL, modified INTEGER NOT NULL, hash TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS doc_labels (hash TEXT PRIMARY KEY, label TEXT NOT NULL, updated INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE labels ADD COLUMN ocr TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 3) createDocTables(db)
    }

    fun cachedHash(id: Long, size: Long, modified: Long): String? =
        readableDatabase.rawQuery(
            "SELECT hash FROM media WHERE id = ? AND size = ? AND modified = ?",
            arrayOf(id.toString(), size.toString(), modified.toString()),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun putHash(id: Long, size: Long, modified: Long, hash: String) {
        val v = ContentValues().apply {
            put("id", id)
            put("size", size)
            put("modified", modified)
            put("hash", hash)
        }
        writableDatabase.insertWithOnConflict("media", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun hasLabel(hash: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM labels WHERE hash = ?", arrayOf(hash)).use { it.moveToFirst() }

    /** Stores a label as the server sends it: {labels:{tag:confidence}, top, caption, text, model}. */
    fun putLabel(hash: String, o: JSONObject) {
        val v = ContentValues().apply {
            put("hash", hash)
            put("top", o.optString("top", "other"))
            put("caption", o.optString("caption", ""))
            put("ocr", o.optString("text", ""))
            put("scores", (o.optJSONObject("labels") ?: JSONObject()).toString())
            put("model", o.optString("model", ""))
            put("updated", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("labels", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun scoresOf(json: String): Map<String, Double> {
        val j = JSONObject(json)
        val scores = HashMap<String, Double>()
        for (k in j.keys()) scores[k] = j.optDouble(k, 0.0)
        return scores
    }

    fun label(hash: String): Label? =
        readableDatabase.rawQuery("SELECT top, caption, scores, ocr FROM labels WHERE hash = ?", arrayOf(hash)).use { c ->
            if (!c.moveToFirst()) null else Label(c.getString(0), c.getString(1), scoresOf(c.getString(2)), c.getString(3) ?: "")
        }

    /** Every label on the phone, by hash (one query, for lists over the whole gallery). */
    fun allLabels(): Map<String, Label> {
        val out = HashMap<String, Label>()
        readableDatabase.rawQuery("SELECT hash, top, caption, scores, ocr FROM labels", null).use { c ->
            while (c.moveToNext()) {
                out[c.getString(0)] = Label(c.getString(1), c.getString(2), scoresOf(c.getString(3)), c.getString(4) ?: "")
            }
        }
        return out
    }

    /** MediaStore id -> (size, modified, hash) for every hashed image. */
    fun allHashes(): Map<Long, Triple<Long, Long, String>> {
        val out = HashMap<Long, Triple<Long, Long, String>>()
        readableDatabase.rawQuery("SELECT id, size, modified, hash FROM media", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = Triple(c.getLong(1), c.getLong(2), c.getString(3))
        }
        return out
    }

    fun keptHashes(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT hash FROM kept", null).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        return out
    }

    fun labelCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM labels", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun keep(hash: String) {
        val v = ContentValues().apply {
            put("hash", hash)
            put("at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("kept", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun isKept(hash: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM kept WHERE hash = ?", arrayOf(hash)).use { it.moveToFirst() }

    // ------------------------------------------------------------ documents

    fun docHash(path: String, size: Long, modified: Long): String? =
        readableDatabase.rawQuery(
            "SELECT hash FROM doc_files WHERE path = ? AND size = ? AND modified = ?",
            arrayOf(path, size.toString(), modified.toString()),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun putDocHash(path: String, size: Long, modified: Long, hash: String) {
        val v = ContentValues().apply {
            put("path", path)
            put("size", size)
            put("modified", modified)
            put("hash", hash)
        }
        writableDatabase.insertWithOnConflict("doc_files", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** path -> (size, modified, hash) for every document hashed so far. */
    fun allDocHashes(): Map<String, Triple<Long, Long, String>> {
        val out = HashMap<String, Triple<Long, Long, String>>()
        readableDatabase.rawQuery("SELECT path, size, modified, hash FROM doc_files", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = Triple(c.getLong(1), c.getLong(2), c.getString(3))
        }
        return out
    }

    /** Stores a document label as the server sends it: {kind, confidence, title, summary, ...}. */
    fun putDocLabel(hash: String, o: JSONObject) {
        val v = ContentValues().apply {
            put("hash", hash)
            put("label", o.toString())
            put("updated", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("doc_labels", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun docLabel(hash: String): JSONObject? =
        readableDatabase.rawQuery("SELECT label FROM doc_labels WHERE hash = ?", arrayOf(hash)).use { c ->
            if (c.moveToFirst()) JSONObject(c.getString(0)) else null
        }

    fun allDocLabels(): Map<String, JSONObject> {
        val out = HashMap<String, JSONObject>()
        readableDatabase.rawQuery("SELECT hash, label FROM doc_labels", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = JSONObject(c.getString(1))
        }
        return out
    }

    companion object {
        @Volatile private var instance: LabelStore? = null

        fun get(ctx: Context): LabelStore =
            instance ?: synchronized(this) { instance ?: LabelStore(ctx.applicationContext).also { instance = it } }
    }
}
