package app.goosle

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * YouTube inside Goosle: the YouTube mobile website with every ad removed,
 * plus Goosle's filters, background play and picture-in-picture.
 * See assets/youtube/goosle.js for how ads are removed from the page.
 */
class YouTubeActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var web: WebView

    private var pageUrl by mutableStateOf(HOME)
    private var playing by mutableStateOf(false)
    private var videoTitle by mutableStateOf("")
    private var hiddenAds by mutableIntStateOf(0)
    private var hiddenShorts by mutableIntStateOf(0)
    private var hiddenSlop by mutableIntStateOf(0)
    private var inPip by mutableStateOf(false)
    private var fullscreenView by mutableStateOf<View?>(null)
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var resumed = false

    private val isWatching get() = pageUrl.contains("/watch")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Thread { Blocklist.load(this) }.start()
        web = buildWebView()
        Player.controller = { cmd -> runOnUiThread { web.evaluateJavascript("window.__goosleMedia && __goosleMedia('$cmd')", null) } }

        web.loadUrl(startUrl(intent) ?: HOME)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> fullscreenCallback?.onCustomViewHidden()
                    web.canGoBack() -> web.goBack()
                    else -> finish()
                }
            }
        })

        setContent { GoosleTheme { Screen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startUrl(intent)?.let { web.loadUrl(it) }
    }

    override fun onResume() { super.onResume(); resumed = true }
    override fun onPause() { super.onPause(); resumed = false }

    override fun onStop() {
        super.onStop()
        // Without background play, stop the video when Goosle leaves the screen (unless it's in a floating window).
        if (!prefs.ytBackgroundPlay && !inPip) Player.control("pause")
    }

    override fun onDestroy() {
        if (Player.controller != null) Player.controller = null
        stopService(Intent(this, PlaybackService::class.java))
        web.destroy()
        super.onDestroy()
    }

    /* ---------------------------------------------------------------- */
    /* WebView                                                           */
    /* ---------------------------------------------------------------- */

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun buildWebView(): WebView = WebView(this).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.setSupportMultipleWindows(false)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        setBackgroundColor(android.graphics.Color.WHITE)

        addJavascriptInterface(Bridge(), "GoosleBridge")

        val script = injectedScript()
        val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStart) {
            // Runs before YouTube's own scripts on every page, which is what lets it remove ads from video data.
            WebViewCompat.addDocumentStartJavaScript(this, script, YOUTUBE_ORIGINS)
        }

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (AdFilter.shouldBlock(request.url, prefs)) EMPTY() else null

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.scheme != "http" && u.scheme != "https") return true // intent:// and app links: stay here
                if (isYouTubeOrSignIn(u.host)) return false
                // Anything else (a link in a description, say) opens in the phone's browser.
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                pageUrl = url
                // Older WebViews can't run scripts at document start; inject as early as possible instead.
                if (!documentStart && isYouTube(Uri.parse(url).host)) view.evaluateJavascript(script, null)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                pageUrl = url
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullscreenView = view
                fullscreenCallback = callback
            }

            override fun onHideCustomView() {
                fullscreenView = null
                fullscreenCallback = null
            }
        }
    }

    private fun injectedScript(): String {
        val ytMode = prefs.mode(Apps.YOUTUBE)
        val cfg = JSONObject()
            .put("hideShorts", ytMode != AppMode.ALLOW)
            .put("hideRecommendations", true)
            .put("hideSlop", prefs.hideSlop)
            .put("slopWords", JSONArray(prefs.slopWords))
            .put("backgroundPlay", prefs.ytBackgroundPlay)
        val js = assets.open("youtube/goosle.js").bufferedReader().use { it.readText() }
        return "window.__goosleConfig = $cfg;\n$js"
    }

    /** Messages from the page script. Called on a background thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun onCounts(ads: Int, shorts: Int, slop: Int) = runOnUiThread {
            hiddenAds = ads; hiddenShorts = shorts; hiddenSlop = slop
        }

        @JavascriptInterface
        fun onPage(url: String) = runOnUiThread { pageUrl = url }

        @JavascriptInterface
        fun onPlayback(isPlaying: Boolean, title: String) = runOnUiThread {
            playing = isPlaying
            videoTitle = title
            updatePlayback()
        }
    }

    /* ---------------------------------------------------------------- */
    /* Background play and picture-in-picture                            */
    /* ---------------------------------------------------------------- */

    private fun updatePlayback() {
        if (prefs.ytBackgroundPlay) {
            val i = Intent(this, PlaybackService::class.java)
                .setAction(PlaybackService.ACTION_UPDATE)
                .putExtra(PlaybackService.EXTRA_TITLE, videoTitle)
                .putExtra(PlaybackService.EXTRA_PLAYING, playing)
            // Android only lets a foreground service start while the app is on screen.
            if (Player.serviceRunning) runCatching { startService(i) }
            else if (playing && resumed) runCatching { startForegroundService(i) }
        }
        if (Build.VERSION.SDK_INT >= 26) runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        val toggle = PendingIntent.getService(
            this, 7, Intent(this, PlaybackService::class.java).setAction(PlaybackService.ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        b.setActions(listOf(
            RemoteAction(
                Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                if (playing) "Pause" else "Play", if (playing) "Pause" else "Play", toggle,
            ),
        ))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(prefs.ytAutoPip && playing && isWatching)
        return b.build()
    }

    private fun enterPip() {
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ does this itself (auto-enter); older versions need a nudge.
        if (Build.VERSION.SDK_INT < 31 && prefs.ytAutoPip && playing && isWatching) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        web.evaluateJavascript("window.__gooslePip && __gooslePip($isInPictureInPictureMode)", null)
    }

    /* ---------------------------------------------------------------- */
    /* Screen                                                            */
    /* ---------------------------------------------------------------- */

    @Composable
    private fun Screen() {
        val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33 && prefs.ytBackgroundPlay &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val fs = fullscreenView
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
                if (!inPip && !isWatching) TopBar()
                AndroidView(factory = { web }, modifier = Modifier.fillMaxWidth().weight(1f))
            }
            if (!inPip && fs == null) {
                if (isWatching) {
                    FilledTonalButton(
                        onClick = ::enterPip,
                        modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(14.dp),
                    ) { Text("⧉  Picture-in-picture") }
                } else {
                    HiddenPill(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(12.dp))
                }
            }
            if (fs != null) {
                AndroidView(factory = { fs }, modifier = Modifier.fillMaxSize().background(Color.Black))
            }
        }
    }

    @Composable
    private fun TopBar() {
        var query by remember { mutableStateOf("") }
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF111111))) {
                    Image(painterResource(R.drawable.goose), "Goosle", Modifier.fillMaxSize().scale(1.5f))
                }
                Spacer(Modifier.width(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search YouTube") },
                    singleLine = true,
                    shape = RoundedCornerShape(99.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (query.isNotBlank()) web.loadUrl(searchUrl(query.trim()))
                    }),
                )
            }
            val topics = prefs.focusTopics
            val onFeed = pageUrl.contains("/feed/") || pageUrl.trimEnd('/').endsWith("youtube.com")
            if (topics.isNotEmpty() && onFeed) {
                Text(
                    "This week you're learning",
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    modifier = Modifier.padding(start = 14.dp, top = 2.dp, bottom = 4.dp),
                )
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(topics) { t ->
                        Button(onClick = { web.loadUrl(searchUrl(t)) }) { Text(t) }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
    }

    @Composable
    private fun HiddenPill(modifier: Modifier) {
        val parts = listOfNotNull(
            hiddenAds.takeIf { it > 0 }?.let { "$it ads" },
            hiddenShorts.takeIf { it > 0 }?.let { "$it Shorts" },
            hiddenSlop.takeIf { it > 0 }?.let { "$it AI slop" },
        )
        if (parts.isEmpty()) return
        Surface(shape = RoundedCornerShape(99.dp), color = Color(0xFF111111), modifier = modifier) {
            Text(
                "Goosle hid " + parts.joinToString(" · "),
                color = Color.White, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }

    companion object {
        const val EXTRA_URL = "app.goosle.youtube.URL"
        const val HOME = "https://m.youtube.com/feed/subscriptions"
        private val YOUTUBE_ORIGINS = setOf("https://m.youtube.com", "https://www.youtube.com", "https://youtube.com")

        private fun EMPTY() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        fun searchUrl(q: String) = "https://m.youtube.com/results?search_query=" + Uri.encode(q)

        fun isYouTube(host: String?) = host != null && (host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be")

        private fun isYouTubeOrSignIn(host: String?) = isYouTube(host) || host != null &&
            (host == "accounts.google.com" || host.endsWith(".google.com") || host == "consent.youtube.com" || host.endsWith(".gstatic.com"))

        /** Turns any YouTube link into its mobile-site address. */
        fun toMobileUrl(raw: String): String? {
            val u = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
            val host = u.host ?: return null
            if (host == "youtu.be") {
                val id = u.pathSegments.firstOrNull() ?: return null
                return "https://m.youtube.com/watch?v=$id"
            }
            if (!isYouTube(host)) return null
            return u.buildUpon().scheme("https").authority("m.youtube.com").build().toString()
        }

        fun open(ctx: Context, url: String? = null) {
            val i = Intent(ctx, YouTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (url != null) i.putExtra(EXTRA_URL, url)
            ctx.startActivity(i)
        }
    }

    private fun startUrl(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_URL)?.let { toMobileUrl(it) } ?: intent?.dataString?.let { toMobileUrl(it) }
}

/** Blocks ad and tracking requests made by the YouTube page. */
object AdFilter {
    private val ESSENTIAL = listOf("googlevideo.com", "ytimg.com", "ggpht.com", "gstatic.com", "googleapis.com", "accounts.google.com")

    fun shouldBlock(uri: Uri, prefs: Prefs): Boolean {
        val host = uri.host?.lowercase() ?: return false
        val path = uri.path.orEmpty()
        // YouTube's own ad and ad-tracking endpoints.
        if (YouTubeActivity.isYouTube(host) || host == "www.google.com") {
            return path.startsWith("/pagead/") || path.startsWith("/api/stats/ads") || path.startsWith("/ptracking") ||
                path.contains("/get_midroll_")
        }
        // Never block what the video and sign-in need.
        if (ESSENTIAL.any { host == it || host.endsWith(".$it") }) return false
        if (host.endsWith("doubleclick.net") || host.endsWith("googlesyndication.com") || host.endsWith("googleadservices.com")) return true
        return Blocklist.isBlocked(host, prefs)
    }
}

/** Connects the notification and picture-in-picture buttons to the video in YouTubeActivity. */
object Player {
    @Volatile var controller: ((String) -> Unit)? = null
    @Volatile var serviceRunning = false
    fun control(cmd: String) { controller?.invoke(cmd) }
}
