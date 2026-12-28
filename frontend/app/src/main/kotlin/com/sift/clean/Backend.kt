package com.sift.clean

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Client for the Sift backend. The phone holds only a device token; the OpenAI key stays on the server. */
object Backend {
    /** [plain] is the server's own sentence, for the screen; [offset] where an upload goes on, or -1. */
    class ApiException(val code: Int, message: String, val plain: String = message, val offset: Long = -1) : Exception(message)

    private class Body(val type: String, val bytes: ByteArray)

    /** Backend from frontend/.env (BACKEND_URL) at build time; the app connects to it on its own. */
    val DEFAULT_URL: String = BuildConfig.BACKEND_URL

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    fun serverUrl(ctx: Context): String = prefs(ctx).getString("server_url", "") ?: ""
    private fun token(ctx: Context): String = prefs(ctx).getString("token", "") ?: ""
    fun isConnected(ctx: Context) = serverUrl(ctx).isNotBlank() && token(ctx).isNotBlank()

    /**
     * Makes sure this phone is registered with the backend from frontend/.env (no UI needed):
     * registers on first use or when the built-in URL changed, then syncs the clean rules.
     */
    @Synchronized
    fun ensureConnected(ctx: Context) {
        val want = DEFAULT_URL.trim().trimEnd('/')
        if (isConnected(ctx) && serverUrl(ctx) == want) return
        register(ctx, want)
        // Settings saved on the server (from before a reinstall) win; otherwise send ours.
        ServerSync.pullOrPushSettings(ctx)
    }

    /**
     * An id for this app install that survives a reinstall (Android ID, which is per device
     * and signing key), hashed so the raw id never leaves the phone.
     */
    private fun installId(ctx: Context): String {
        @Suppress("HardwareIds")
        val raw = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: return ""
        return Gallery.sha256(("sift-install:$raw").byteInputStream()).take(40)
    }

    /** Registers this phone with the server and stores the device token it returns. */
    fun register(ctx: Context, url: String): String {
        val base = url.trim().trimEnd('/')
        require(base.startsWith("http://") || base.startsWith("https://")) {
            "Server URL must start with http:// or https://"
        }
        val body = JSONObject()
            .put("name","${Build.MANUFACTURER} ${Build.MODEL}")
        val install = installId(ctx)
        if (install.isNotEmpty()) body.put("install_id", install)
        val res = JSONObject(call(base, "POST", "/v1/devices/register", null, json(body.toString())))
        prefs(ctx).edit()
            .putString("server_url", base)
            .putString("token", res.getString("token"))
            .putString("device_id", res.getString("device_id"))
            .apply()
        return res.getString("device_id")
    }

    fun health(ctx: Context): JSONObject = JSONObject(call(serverUrl(ctx), "GET", "/health", null, null))

    /** -> {known:{hash:{labels,top,caption,model,taxonomy_v}}, unknown:[hash]} */
    fun lookup(ctx: Context, hashes: List<String>): JSONObject {
        val body = JSONObject().put("hashes", JSONArray(hashes))
        return JSONObject(authed(ctx, "POST", "/v1/lookup", json(body.toString())))
    }

    /**
     * Uploads thumbnails for the LLM. One multipart field "items" (JSON) plus one
     * file per image, named by its hash. -> {results:[...], errors:[{hash,error,retryable,fatal}]}
     */
    fun classify(ctx: Context, items: List<Pair<String, Gallery.Img>>, thumbs: Map<String, ByteArray>): JSONObject {
        val meta = JSONArray()
        for ((hash, im) in items) {
            meta.put(
                JSONObject()
                    .put("hash", hash)
                    .put("bucket", im.bucket)
                    .put("rel_path", im.rel)
                    .put("size", im.size)
                    .put("width", im.width)
                    .put("height", im.height),
            )
        }
        val boundary = "----sift" + System.nanoTime()
        val out = ByteArrayOutputStream()
        fun text(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        text("--$boundary\r\nContent-Disposition: form-data; name=\"items\"\r\n\r\n")
        text(meta.toString())
        text("\r\n")
        for ((hash, _) in items) {
            val bytes = thumbs[hash] ?: continue
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$hash\"; filename=\"$hash.jpg\"\r\n")
            text("Content-Type: image/jpeg\r\n\r\n")
            out.write(bytes)
            text("\r\n")
        }
        text("--$boundary--\r\n")
        val body = Body("multipart/form-data; boundary=$boundary", out.toByteArray())
        return JSONObject(authed(ctx, "POST", "/v1/classify", body, readTimeoutMs = 5 * 60_000))
    }

    /** Document labels the server already has. -> {known:{hash:{kind,title,summary,...}}, unknown:[hash]} */
    fun docLookup(ctx: Context, hashes: List<String>): JSONObject {
        val body = JSONObject().put("hashes", JSONArray(hashes))
        return JSONObject(authed(ctx, "POST", "/v1/documents/lookup", json(body.toString())))
    }

    /**
     * Sends the words read from up to 10 documents (or a first-page picture for scans) for the AI to sort.
     * -> {results:[{hash,kind,confidence,title,summary,...}], errors:[{hash,error,pending,fatal}]}
     */
    fun docClassify(ctx: Context, docs: JSONArray): JSONObject {
        val body = JSONObject().put("docs", docs)
        return JSONObject(authed(ctx, "POST", "/v1/documents/classify", json(body.toString()), readTimeoutMs = 5 * 60_000))
    }

    fun getRules(ctx: Context): JSONArray = JSONArray(authed(ctx, "GET", "/v1/rules", null))

    fun putRules(ctx: Context, rules: JSONArray) {
        authed(ctx, "PUT", "/v1/rules", json(rules.toString()))
    }

    /** Device settings: {kinds, min_conf, test_mode, schedule:{freq,time,first_at,repeat_days}, updated_at}. */
    fun getSettings(ctx: Context): JSONObject = JSONObject(authed(ctx, "GET", "/v1/settings", null))

    fun putSettings(ctx: Context, s: JSONObject): JSONObject = JSONObject(authed(ctx, "PUT", "/v1/settings", json(s.toString())))

    /** One part of the phone's photo list; the last part has done=true and replaces the old list. */
    fun inventory(ctx: Context, syncId: String, hashes: List<String>, done: Boolean): JSONObject {
        val body = JSONObject().put("sync_id", syncId).put("hashes", JSONArray(hashes)).put("done", done)
        return JSONObject(authed(ctx, "POST", "/v1/inventory", json(body.toString())))
    }

    /** Clean history: trash, delete_forever, restore, trash_deleted, clean_run, scan. */
    fun events(ctx: Context, events: JSONArray) {
        authed(ctx, "POST", "/v1/events", json(JSONObject().put("events", events).toString()))
    }

    /** "Move to cloud" (cloud.js on the server); [path] is what comes after /v1/cloud. */
    fun cloud(ctx: Context, method: String, path: String, body: JSONObject? = null, bytes: ByteArray? = null): JSONObject =
        JSONObject(authed(ctx, method, "/v1/cloud$path", body?.let { json(it.toString()) } ?: (bytes ?: if (method == "POST") ByteArray(0) else null)?.let { Body("application/octet-stream", it) }, readTimeoutMs = 3 * 60_000))

    /** A file from the cloud, from byte [from] on. */
    fun cloudOpen(ctx: Context, path: String, from: Long): InputStream {
        val c = URL(serverUrl(ctx) + "/v1/cloud" + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.setRequestProperty("Authorization", "Bearer ${token(ctx)}")
        c.setRequestProperty("Accept-Encoding", "identity")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        val ok = if (from > 0) 206 else 200
        if (c.responseCode != ok) try { throw problem(c, path) } finally { c.disconnect() }
        return object : FilterInputStream(c.inputStream) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = `in`.read(b, off, len)
            override fun close() { try { super.close() } finally { c.disconnect() } }
        }
    }

    /** Address and headers of a file in the cloud, for Android's own player. The token goes to our server only. */
    fun cloudAddress(ctx: Context, path: String): Pair<android.net.Uri, Map<String, String>> =
        android.net.Uri.parse(serverUrl(ctx) + "/v1/cloud" + path) to mapOf("Authorization" to "Bearer ${token(ctx)}")

    private fun problem(c: HttpURLConnection, path: String): ApiException {
        val code = c.responseCode
        val text = c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        val j = try { JSONObject(text) } catch (_: Exception) { null }
        // Proxy error pages (nginx 413/502/504) are HTML: keep just the title.
        val msg = (j?.optString("error", text) ?: Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1) ?: text).take(300)
        return ApiException(code, "HTTP $code from ${path.substringBefore('?')}: $msg", msg.ifEmpty { "The server answered with error $code" }, j?.optLong("offset", -1) ?: -1)
    }

    /** Tokens and dollars spent on the LLM so far. */
    fun stats(ctx: Context): JSONObject = JSONObject(authed(ctx, "GET", "/v1/stats", null))

    private fun json(s: String) = Body("application/json", s.toByteArray(Charsets.UTF_8))

    private fun authed(ctx: Context, method: String, path: String, body: Body?, readTimeoutMs: Int = 60_000): String {
        check(isConnected(ctx)) { "Not connected to the AI server yet" }
        try {
            return call(serverUrl(ctx), method, path, token(ctx), body, readTimeoutMs)
        } catch (e: ApiException) {
            // Token unknown to the server (for example a new database): register again next time.
            if (e.code == 401) prefs(ctx).edit().remove("token").apply()
            throw e
        }
    }

    private fun call(
        base: String,
        method: String,
        path: String,
        token: String?,
        body: Body?,
        readTimeoutMs: Int = 60_000,
    ): String {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = readTimeoutMs
            c.setRequestProperty("Accept", "application/json")
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", body.type)
                c.setFixedLengthStreamingMode(body.bytes.size)
                c.outputStream.use { it.write(body.bytes) }
            }
            if (c.responseCode !in 200..299) throw problem(c, path)
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }
}
