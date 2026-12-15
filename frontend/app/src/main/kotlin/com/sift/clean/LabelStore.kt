package com.sift.clean

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * On-phone cache: MediaStore id -> content hash, hash -> AI label, and hashes the
 * user restored from trash (never moved again).
 */
class LabelStore private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "sift.db", null, 1) {

    class Label(val top: String, val caption: String, val scores: Map<String, Double>)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE media (id INTEGER PRIMARY KEY, size INTEGER NOT NULL, modified INTEGER NOT NULL, hash TEXT NOT NULL)")
        db.execSQL("CREATE TABLE labels (hash TEXT PRIMARY KEY, top TEXT NOT NULL, caption TEXT NOT NULL, scores TEXT NOT NULL, model TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE kept (hash TEXT PRIMARY KEY, at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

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

    /** Stores a label as the server sends it: {labels:{tag:confidence}, top, caption, model}. */
    fun putLabel(hash: String, o: JSONObject) {
        val v = ContentValues().apply {
            put("hash", hash)
            put("top", o.optString("top", "other"))
            put("caption", o.optString("caption", ""))
            put("scores", (o.optJSONObject("labels") ?: JSONObject()).toString())
            put("model", o.optString("model", ""))
            put("updated", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("labels", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun label(hash: String): Label? =
        readableDatabase.rawQuery("SELECT top, caption, scores FROM labels WHERE hash = ?", arrayOf(hash)).use { c ->
            if (!c.moveToFirst()) {
                null
            } else {
                val j = JSONObject(c.getString(2))
                val scores = HashMap<String, Double>()
                for (k in j.keys()) scores[k] = j.optDouble(k, 0.0)
                Label(c.getString(0), c.getString(1), scores)
            }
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

    companion object {
        @Volatile private var instance: LabelStore? = null

        fun get(ctx: Context): LabelStore =
            instance ?: synchronized(this) { instance ?: LabelStore(ctx.applicationContext).also { instance = it } }
    }
}
