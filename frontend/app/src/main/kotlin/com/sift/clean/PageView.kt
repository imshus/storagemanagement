package com.sift.clean

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.File

/**
 * A Word file or a saved web page as pages of paper, drawn by Android's own web view: scroll, pinch or
 * double tap to zoom. Nothing here reaches the internet and no script runs: every address is answered by
 * the app itself, with a picture of the file or with nothing.
 */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
class PageView(ctx: Context, private val onTap: () -> Unit, private val onLink: (Uri) -> Unit, /** Android has closed the web view, for want of memory. */ private val onGone: () -> Unit) : WebView(ctx) {
    /** The file whose pictures are asked for. */
    @Volatile private var file: File? = null

    init {
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        settings.run {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            saveFormDataOff(this)
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = 100 // paper does not follow the letter size of the phone; pinch instead
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
            cacheMode = WebSettings.LOAD_NO_CACHE
            // Paper is white, at night too.
            if (Build.VERSION.SDK_INT >= 33) isAlgorithmicDarkeningAllowed = false
            else if (Build.VERSION.SDK_INT >= 29) @Suppress("DEPRECATION") { forceDark = WebSettings.FORCE_DARK_OFF }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val at = request.url.toString()
                val b = if (!at.startsWith(Paper.HOME)) null else file?.let { f -> try { WordPage.picture(f, Uri.decode(at.removePrefix(Paper.HOME)).lowercase(java.util.Locale.ROOT)) } catch (_: Throwable) { null } }
                return if (b == null) WebResourceResponse("text/plain", "utf-8", 404, "Not here", emptyMap(), ByteArrayInputStream(ByteArray(0))) else WebResourceResponse(kind(b), null, ByteArrayInputStream(b))
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.hasGesture()) onLink(request.url) // a page that wants to go elsewhere by itself stays
                return true
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { onGone(); return true }
        }
    }

    @Suppress("DEPRECATION")
    private fun saveFormDataOff(s: WebSettings) { s.saveFormData = false }

    private fun kind(b: ByteArray): String = when {
        b.size > 3 && b[0] == 0x89.toByte() -> "image/png"
        b.size > 3 && b[0] == 'G'.code.toByte() -> "image/gif"
        b.size > 3 && b[0] == 'B'.code.toByte() -> "image/bmp"
        b.size > 3 && b[0] == 'R'.code.toByte() -> "image/webp"
        b.size > 3 && b[0] == '<'.code.toByte() -> "image/svg+xml"
        else -> "image/jpeg"
    }

    /** Shows [html]; its pictures come out of [f]. [paper]: dark around the pages, else white like a web page. */
    fun show(f: File?, html: String, paper: Boolean) {
        file = f
        setBackgroundColor(if (paper) Color.BLACK else Color.WHITE)
        loadDataWithBaseURL(Paper.HOME, html, "text/html", "utf-8", null)
        scrollTo(0, 0)
    }

    fun clear() {
        file = null
        stopLoading()
        loadDataWithBaseURL(null, "", "text/html", "utf-8", null)
        clearHistory()
    }

    /** Can the page itself still follow a finger that moves right ([dir] > 0) or left? */
    fun canPan(dir: Int): Boolean = canScrollHorizontally(-dir)

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (hitTestResult.type !in LINKS) onTap()
            return false
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        taps.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) parent?.requestDisallowInterceptTouchEvent(true) // two fingers: zoom, not the next file
        return super.onTouchEvent(e)
    }

    companion object {
        private val LINKS = setOf(HitTestResult.SRC_ANCHOR_TYPE, HitTestResult.SRC_IMAGE_ANCHOR_TYPE, HitTestResult.EMAIL_TYPE, HitTestResult.PHONE_TYPE, HitTestResult.GEO_TYPE)
        private const val MOST = 6_000_000
        private val CHARSET = Regex("""charset\s*=\s*["']?\s*([\w\-]+)""", RegexOption.IGNORE_CASE)

        /** A saved web page as text, closed off from the internet. */
        fun web(f: File): String {
            val b = f.inputStream().use { s -> val o = java.io.ByteArrayOutputStream(); val p = ByteArray(1 shl 16); while (o.size() < MOST) { val n = s.read(p); if (n < 0) break; o.write(p, 0, n) }; o.toByteArray() }
            fun mark(vararg x: Int) = b.size > x.size && x.indices.all { b[it] == x[it].toByte() }
            val set = when {
                mark(0xFF, 0xFE) || mark(0xFE, 0xFF) -> Charsets.UTF_16
                mark(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8
                else -> CHARSET.find(String(b, 0, minOf(b.size, 3000), Charsets.ISO_8859_1))?.let { try { java.nio.charset.Charset.forName(it.groupValues[1]) } catch (_: Exception) { null } } ?: Charsets.UTF_8
            }
            return "<!DOCTYPE html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\">" + String(b, set).trimStart('\uFEFF')
        }
    }
}
