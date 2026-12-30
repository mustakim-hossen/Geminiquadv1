package com.mustakim.geminiquad

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.*
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat

/** Implemented by MainActivity: anything that needs an Activity result. */
interface WebHost {
    fun chooseFiles(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
    fun requestWebPermission(request: PermissionRequest)
    fun download(profile: String, url: String, userAgent: String, disposition: String?, mime: String?)
    fun loginBlocked(boxId: Int)
}

/** Owns the 4 live WebViews. Swapping only moves them; it never reloads. */
@SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
class WebViewPoolManager(private val activity: Activity, private val host: WebHost) {
    val views = arrayOfNulls<WebView>(4)
    private val prefs = activity.getSharedPreferences("profiles", 0)

    /** A cleared box moves to a fresh profile name; the old one is deleted on a later start. */
    private fun profileName(box: Box): String {
        val gen = prefs.getInt("gen${box.id}", 0)
        return if (gen == 0) box.profile else "${box.profile}_$gen"
    }

    fun deletePendingProfiles() {
        val stale = prefs.getStringSet("stale", emptySet()).orEmpty()
        val left = stale.filter { runCatching { ProfileStore.getInstance().deleteProfile(it) }.isFailure }
        prefs.edit().putStringSet("stale", left.toSet()).apply()
    }

    fun get(box: Box): WebView = views[box.id] ?: create(box).also {
        views[box.id] = it
        it.loadUrl(box.homeUrl)
    }

    private fun userAgent(mode: UaMode): String {
        val system = WebSettings.getDefaultUserAgent(activity)
        val chrome = Regex("Chrome/[\\d.]+").find(system)?.value ?: "Chrome/130.0.0.0"
        return when (mode) {
            UaMode.CLEAN -> system.replace("; wv", "").replace("Version/4.0 ", "")
            UaMode.DESKTOP -> "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
            UaMode.SYSTEM -> system
        }
    }

    private fun configure(web: WebView, box: Box) {
        WebViewCompat.setProfile(web, profileName(box)) // must come before any other use
        val cookies = WebViewCompat.getProfile(web).cookieManager
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(web, true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = userAgent(box.ua)
        }
        web.setBackgroundColor(android.graphics.Color.BLACK)
    }

    private fun client(box: Box) = object : WebViewClient() {
        private fun check(url: String?) {
            if (url?.contains("disallowed_useragent") == true) host.loginBlocked(box.id)
        }
        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) = check(url)
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
            if (request.isForMainFrame) check(request.url.toString())
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            destroy(box.id) // the UI calls get() again to rebuild it
            activity.recreate()
            return true
        }
    }

    private fun create(box: Box): WebView = WebView(activity).also { web ->
        configure(web, box)
        web.webViewClient = client(box)
        web.webChromeClient = chrome(box)
        web.setDownloadListener { url, ua, disposition, mime, _ ->
            host.download(profileName(box), url, ua, disposition, mime)
        }
    }

    private fun chrome(box: Box): WebChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams) =
            host.chooseFiles(callback, params)
        override fun onPermissionRequest(request: PermissionRequest) = host.requestWebPermission(request)
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val popup = WebView(activity)
            configure(popup, box)
            val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar)
            popup.webViewClient = client(box)
            popup.webChromeClient = object : WebChromeClient() {
                override fun onCloseWindow(window: WebView) = dialog.dismiss()
            }
            dialog.setContentView(popup)
            dialog.setOnDismissListener { popup.destroy() }
            dialog.show()
            (resultMsg.obj as WebView.WebViewTransport).webView = popup
            resultMsg.sendToTarget()
            return true
        }
    }

    fun applyUa(box: Box) = views[box.id]?.let {
        it.settings.userAgentString = userAgent(box.ua)
        it.loadUrl(box.homeUrl)
    }

    private fun destroy(id: Int) {
        views[id]?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        views[id] = null
    }

    fun clearSession(box: Box, done: () -> Unit) {
        val old = profileName(box)
        val profile = ProfileStore.getInstance().getOrCreateProfile(old)
        views[box.id]?.clearCache(true)
        destroy(box.id)
        profile.webStorage.deleteAllData()
        profile.geolocationPermissions.clearAll()
        val stale = prefs.getStringSet("stale", emptySet()).orEmpty() + old
        prefs.edit().putInt("gen${box.id}", prefs.getInt("gen${box.id}", 0) + 1)
            .putStringSet("stale", stale).commit()
        profile.cookieManager.removeAllCookies { profile.cookieManager.flush(); done() }
    }

    fun flush() = (0..3).forEach { i ->
        views[i]?.let { WebViewCompat.getProfile(it).cookieManager.flush() }
    }

    fun destroyAll() = (0..3).forEach { destroy(it) }
}
