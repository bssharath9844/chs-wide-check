package com.chscup.widecheck

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        // The app's page lives on your GitHub website. The app keeps a saved copy,
        // so it opens instantly and also works with no internet.
        const val REMOTE = "https://bssharath9844.github.io/chs-wide-check/index.html"
        const val HOME = "https://appassets.androidplatform.net/app/index.html"
    }

    private lateinit var web: WebView
    private var pendingPermission: PermissionRequest? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var tts: TextToSpeech? = null

    // Asks Android for the camera, then answers the page's camera request.
    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val request = pendingPermission
            pendingPermission = null
            if (request != null) {
                if (granted) request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else request.deny()
            }
        }

    // "Open a video" button: pick a video from the phone.
    private val pickVideo =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            fileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            fileCallback = null
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = WebView(this)
        setContentView(web)

        // Serves the app's own page from assets/www over a secure https address,
        // which the camera needs.
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/app/", WebViewAssetLoader.PathHandler { path ->
                if (path == "index.html") {
                    val saved = File(filesDir, "www/index.html")
                    val stream = if (saved.exists() && saved.length() > 20000) saved.inputStream() else assets.open("www/index.html")
                    WebResourceResponse("text/html", "utf-8", stream)
                } else null
            })
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            userAgentString = "$userAgentString WideCheckApp/1.0"
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == "appassets.androidplatform.net") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, url)); true
                } catch (e: Exception) {
                    true
                }
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                        val has = ContextCompat.checkSelfPermission(
                            this@MainActivity, Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (has) {
                            request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                        } else {
                            pendingPermission = request
                            cameraPermission.launch(Manifest.permission.CAMERA)
                        }
                    } else {
                        request.deny()
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                return try {
                    pickVideo.launch("video/*"); true
                } catch (e: Exception) {
                    fileCallback = null; false
                }
            }
        }

        // Says "Wide" / "Not wide" out loud.
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale.UK
        }
        web.addJavascriptInterface(Bridge(), "Android")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

        if (savedInstanceState == null) {
            web.loadUrl(HOME)
        } else {
            web.restoreState(savedInstanceState)
        }
        checkForUpdate()
    }

    // Downloads the newest page from GitHub in the background. If it changed,
    // it is saved and shown straight away (unless the live camera is already running,
    // then it is used the next time the app opens).
    private fun checkForUpdate() {
        Thread {
            try {
                val c = URL(REMOTE + "?t=" + System.currentTimeMillis()).openConnection() as HttpURLConnection
                c.useCaches = false
                c.connectTimeout = 8000
                c.readTimeout = 15000
                if (c.responseCode != 200) return@Thread
                val bytes = c.inputStream.use { it.readBytes() }
                val text = String(bytes, Charsets.UTF_8)
                if (bytes.size < 20000 || !text.contains("Wide Check") || !text.contains("</html>")) return@Thread
                val dir = File(filesDir, "www").apply { mkdirs() }
                val saved = File(dir, "index.html")
                if (saved.exists() && saved.readBytes().contentEquals(bytes)) return@Thread
                val tmp = File(dir, "index.tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(saved)
                runOnUiThread {
                    web.evaluateJavascript("(function(){var b=document.getElementById('lvbad');return !!(b&&!b.hidden)})()") { live ->
                        if (live != "true") web.loadUrl(HOME)
                    }
                }
            } catch (e: Exception) {
                // No internet: keep using the saved copy.
            }
        }.start()
    }

    inner class Bridge {
        @JavascriptInterface
        fun speak(text: String) {
            val p = Bundle()
            p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, p, "widecheck")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        tts?.shutdown()
        web.destroy()
        super.onDestroy()
    }
}
