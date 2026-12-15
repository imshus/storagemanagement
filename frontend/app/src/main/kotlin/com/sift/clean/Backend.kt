package com.sift.clean

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Client for the Sift backend. The phone holds only a device token; the OpenAI key stays on the server. */
object Backend {
    class ApiException(val code: Int, message: String) : Exception(message)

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
        val serverRules = Rules.fromJson(getRules(ctx))
        if (serverRules.isNotEmpty()) Rules.save(ctx, serverRules) else putRules(ctx, Rules.toJson(Rules.load(ctx)))
    }

    /** Registers this phone with the server and stores the device token it returns. */
    fun register(ctx: Context, url: String): String {
        val base = url.trim().trimEnd('/')
        require(base.startsWith("http://") || base.startsWith("https://")) {
            "Server URL must start with http:// or https://"
        }
        val body = JSONObject()
            .put("name","${Build.MANUFACTURER} ${Build.MODEL}")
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

    fun getRules(ctx: Context): JSONArray = JSONArray(authed(ctx, "GET", "/v1/rules", null))

    fun putRules(ctx: Context, rules: JSONArray) {
        authed(ctx, "PUT", "/v1/rules", json(rules.toString()))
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
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).optString("error", text)
                } catch (_: Exception) {
                    // Proxy error pages (nginx 413/502/504) are HTML: keep just the title.
                    Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1) ?: text
                }
                throw ApiException(code, "HTTP $code from $path: ${msg.take(300)}")
            }
            return text
        } finally {
            c.disconnect()
        }
    }
}
