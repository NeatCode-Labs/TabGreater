package com.neatcode.tabgreater.feature.chart

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.runtime.mutableIntStateOf
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebResourceErrorCompat
import java.io.ByteArrayInputStream
import java.util.Locale

/** Origin the asset loader serves the chart from; also the web-message listener's allow-list. */
const val CHART_ORIGIN: String = "https://appassets.androidplatform.net"

/** The page the WebView loads. */
const val CHART_URL: String = "$CHART_ORIGIN/assets/chart/index.html"

/** Name of the injected bridge object; `chart.js` talks to `window.Native`. */
private const val BRIDGE_OBJECT = "Native"

/** The local page and the native surface use the same background from the host theme. */
internal data class ChartAppearance(val isLight: Boolean, val backgroundArgb: Int) {
    private val themeName = if (isLight) "light" else "dark"
    private val rgb = "%06x".format(Locale.ROOT, backgroundArgb and 0xFFFFFF)

    val initialUrl get() = "$CHART_URL#$themeName-$rgb"
    val applyScript get() = "tg.setTheme('$themeName','#$rgb')"
}

internal enum class ChartWebViewSupport { SUPPORTED, UNSUPPORTED, UNAVAILABLE }

/**
 * Builds the chart WebView: local assets only, no navigation, no cache, no zoom controls, and the
 * `Native` message listener installed **before** `loadUrl` so it exists at document start.
 *
 * The native surface and the page's first paint use the host theme. The URL fragment is local
 * to the page and lets it apply the colours before the chart scripts are loaded.
 */
@SuppressLint("SetJavaScriptEnabled")
private fun createChartWebView(
    context: Context,
    bridge: ChartBridge,
    debuggable: Boolean,
    appearance: ChartAppearance,
): WebView {
    check(ChartWebViewCache.supportStatus() == ChartWebViewSupport.SUPPORTED) {
        "WebView message listener is not supported"
    }
    val pageToken = bridge.onPageStarted()
    val loader = WebViewAssetLoader.Builder()
        .setDomain("appassets.androidplatform.net")
        .setHttpAllowed(false)
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .build()

    val webView = WebView(context)
    return try {
        webView.apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        setBackgroundColor(appearance.backgroundArgb)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        overScrollMode = View.OVER_SCROLL_NEVER
        isScrollbarFadingEnabled = false
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        isNestedScrollingEnabled = false // WebView implements NestedScrollingChild
        isFocusableInTouchMode = true

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            // `databaseEnabled` is deprecated (Web SQL is gone) — nothing to switch off.
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = 100 // the canvas is laid out in CSS pixels: ignore system font scaling
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }
        if (debuggable) WebView.setWebContentsDebuggingEnabled(true)

        webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                loader.shouldInterceptRequest(request.url) ?: WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    403,
                    "Forbidden",
                    emptyMap(),
                    ByteArrayInputStream(ByteArray(0)),
                )

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceErrorCompat) {
                if (!request.isForMainFrame) return
                Log.e(CHART_LOG_TAG, "main-frame load failed, code=${error.errorCode}")
                ChartWebViewCache.onPageLoadFailure(view, pageToken)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (!request.isForMainFrame || errorResponse.statusCode < 400) return
                Log.e(CHART_LOG_TAG, "main-frame HTTP failure, status=${errorResponse.statusCode}")
                ChartWebViewCache.onPageLoadFailure(view, pageToken)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.e(CHART_LOG_TAG, "render process gone, crashed=${detail.didCrash()}")
                // Detach and destroy so the OOM-killed renderer cannot take the app down with it.
                (view.parent as? ViewGroup)?.removeView(view)
                ChartWebViewCache.onRendererFailure(view, pageToken)
                view.destroy()
                return true
            }
        }

        WebViewCompat.addWebMessageListener(this, BRIDGE_OBJECT, setOf(CHART_ORIGIN)) { _, message, sourceOrigin, isMainFrame, replyProxy ->
            if (!isMainFrame) return@addWebMessageListener
            if (sourceOrigin.toString() != CHART_ORIGIN) return@addWebMessageListener
            message.data?.let { bridge.handle(it, replyProxy, pageToken) }
        }

        bridge.webView = this
        loadUrl(appearance.initialUrl)
        }
    } catch (error: Exception) {
        (webView.parent as? ViewGroup)?.removeView(webView)
        runCatching { webView.destroy() }
        throw error
    }
}

/**
 * One WebView per process, kept alive across chart-screen entries (the provider init plus the
 * 234 KB bundle parse costs a few hundred milliseconds on a cold open).
 *
 * [trim] is called from `Application.onTrimMemory` at `TRIM_MEMORY_MODERATE` and above — never on
 * `UI_HIDDEN`, or the warm-start benefit is thrown away every time the user leaves the app.
 */
object ChartWebViewCache {

    private var cached: WebView? = null
    // Resources on a cached View change in place. Keep the value its renderer was built for.
    private var cachedDensityDpi = 0
    private var owner: ChartBridge? = null
    private var hostVisible = false
    private val _generation = mutableIntStateOf(0)

    /**
     * Bumped every time the cached instance dies. `ChartView` reads it as Compose state and keys
     * its whole WebView subtree on it, so a destroyed WebView is rebuilt on the next frame instead
     * of leaving the open chart a blank box (findings 1 / 11 / 23).
     */
    val generation: Int get() = _generation.intValue

    /** Feature gate must be checked before a [WebView] is constructed. */
    internal fun supportStatus(): ChartWebViewSupport = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            ChartWebViewSupport.SUPPORTED
        } else {
            ChartWebViewSupport.UNSUPPORTED
        }
    } catch (error: Exception) {
        Log.e(CHART_LOG_TAG, "WebView feature check failed", error)
        ChartWebViewSupport.UNAVAILABLE
    }

    /** The cached WebView, created (and re-created after a renderer crash) on demand. */
    internal fun obtain(
        context: Context,
        bridge: ChartBridge,
        debuggable: Boolean,
        appearance: ChartAppearance,
        visible: Boolean,
    ): Result<WebView> {
        val densityDpi = context.resources.configuration.densityDpi
        // A reparented renderer can still composite at the old display scale even though
        // CSS reports the new size. This clips the axes and misaligns drawing hit targets.
        // ChartView already keys the incoming host on density, so no extra restart is needed.
        // The JavaScript message listener is bound to the bridge that created this page.
        // Reusing it for a different bridge would deliver replies to the previous owner.
        if (cached != null && (owner !== bridge || cachedDensityDpi != densityDpi)) discardCachedPage()
        owner = bridge
        hostVisible = visible
        val existing = cached
        if (existing != null) {
            bridge.webView = existing
            (existing.parent as? ViewGroup)?.removeView(existing)
            existing.setBackgroundColor(appearance.backgroundArgb)
            return Result.success(existing)
        }
        // Application context: the WebView outlives the activity that first showed it.
        return try {
            Result.success(createChartWebView(context.applicationContext, bridge, debuggable, appearance).also {
                cached = it
                cachedDensityDpi = densityDpi
            })
        } catch (error: Exception) {
            Log.e(CHART_LOG_TAG, "WebView construction failed", error)
            detachBridge()
            hostVisible = false
            Result.failure(error)
        }
    }

    /**
     * Whether a chart screen is on screen right now: `true` from [obtain] and from the host's
     * `ON_START`, `false` on its `ON_STOP` and when the host is disposed. It is the only thing
     * [trim] consults — a backgrounded chart screen may lose its WebView (the generation counter
     * rebuilds it on return), a visible one may not.
     */
    internal fun setHostVisible(visible: Boolean) {
        hostVisible = visible
    }

    /**
     * Destroys the cached instance so the next [obtain] builds a fresh one. Must run on the main
     * thread ([WebView.destroy] does); the bridge is detached first so nothing can evaluate JS in
     * a destroyed WebView afterwards.
     *
     * A no-op while a chart screen is showing the WebView: `TRIM_MEMORY_RUNNING_CRITICAL` is a
     * *foreground* level, and throwing the canvas away under the user's finger is worse than
     * holding the memory for as long as the chart is on screen (finding 23).
     */
    fun trim() {
        if (hostVisible) {
            Log.i(CHART_LOG_TAG, "trim ignored: the chart screen is showing the WebView")
            return
        }
        destroyCached()
    }

    /** Drops a failed page, detaches the bridge and removes the WebView; the caller destroys it. */
    internal fun onRendererFailure(
        view: WebView,
        pageToken: Long,
        message: String = "The chart renderer stopped unexpectedly.",
    ) {
        val currentOwner = owner ?: return
        if (cached !== view || currentOwner.activePageToken != pageToken) return
        val retryAutomatically = currentOwner.onRendererFailure(pageToken, message)
        detachBridge()
        (view.parent as? ViewGroup)?.removeView(view)
        cached = null
        if (retryAutomatically) _generation.intValue++
    }

    /** A failed main-frame resource should use the same bounded recovery as a dead renderer. */
    internal fun onPageLoadFailure(view: WebView, pageToken: Long) {
        onRendererFailure(view, pageToken, "The chart page could not be loaded.")
        if (cached !== view) view.destroy()
    }

    /** Treats a foreground handshake or required JavaScript evaluation timeout as renderer loss. */
    internal fun onStartupFailure(view: WebView, hostToken: Long, targetToken: Long, pageToken: Long) {
        val bridge = owner ?: return
        // A screen can be disposed after its wait starts while a newer host has already reused
        // this same cached WebView. Its timeout must never tear down the newer host's page.
        if (cached !== view || !bridge.isCurrentChart(hostToken, targetToken, pageToken)) return
        onRendererFailure(view, pageToken)
        if (cached !== view) view.destroy()
    }

    /** Destroys the failed renderer and rebuilds it after an explicit user Retry. */
    fun manualRetry(bridge: ChartBridge) {
        if (supportStatus() == ChartWebViewSupport.UNSUPPORTED) return
        if (owner != null && owner !== bridge) return
        bridge.onManualRetry()
        destroyCached()
    }

    private fun destroyCached() {
        discardCachedPage()
        _generation.intValue++
    }

    private fun discardCachedPage() {
        detachBridge()
        cached?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        cached = null
        cachedDensityDpi = 0
    }

    private fun detachBridge() {
        owner?.let { bridge ->
            bridge.close()
            bridge.webView = null
        }
        owner = null
    }
}
