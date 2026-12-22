package com.coruscant.horizon

import android.annotation.SuppressLint
import android.content.ContentValues
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import kotlin.system.exitProcess

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var isExiting = false
    private var webViewDestroyed = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private inner class AndroidBridge {
        @JavascriptInterface
        fun savePhoto(dataUrl: String, filename: String): Boolean {
            return try {
                val base64Part = dataUrl.substringAfter("base64,", "")
                if (base64Part.isEmpty()) return false
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val safeName = filename.ifBlank { "coruscant_${System.currentTimeMillis()}.jpg" }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(
                            MediaStore.Images.Media.RELATIVE_PATH,
                            "${Environment.DIRECTORY_PICTURES}/CoruscantHorizon"
                        )
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return false
                    resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    true
                } else {
                    false
                }
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun exitApp() {
            runOnUiThread {
                fullShutdownApp()
            }
        }
    }

    private fun pauseWebAudioAndView() {
        if (webViewDestroyed) return
        try {
            webView.evaluateJavascript(
                "try{window.__horizonSuspendAudio&&window.__horizonSuspendAudio();}catch(e){}",
                null
            )
            webView.onPause()
            webView.pauseTimers()
        } catch (_: Throwable) {
            // Ignore lifecycle cleanup errors
        }
    }

    private fun destroyWebViewSafely() {
        if (webViewDestroyed) return
        webViewDestroyed = true
        try {
            webView.evaluateJavascript(
                "try{window.__horizonStopAndDisposeAudio&&window.__horizonStopAndDisposeAudio();}catch(e){}",
                null
            )
            webView.stopLoading()
            webView.onPause()
            webView.pauseTimers()
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.removeAllViews()
            webView.destroy()
        } catch (_: Throwable) {
            // Ignore destroy errors
        }
    }

    private fun fullShutdownApp() {
        if (isExiting) return
        isExiting = true
        try {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            destroyWebViewSafely()
            finishAndRemoveTask()
        } catch (_: Throwable) {
            try {
                finish()
            } catch (_: Throwable) {
                // Ignore
            }
        }
        mainHandler.postDelayed({
            Process.killProcess(Process.myPid())
            exitProcess(0)
        }, 120L)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        webView = WebView(this)
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.setBackgroundColor(0xFF06090F.toInt())
        setContentView(webView)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        hideSystemBars()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!webViewDestroyed && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    fullShutdownApp()
                }
            }
        })
    }

    override fun onPause() {
        if (!isExiting) {
            pauseWebAudioAndView()
        }
        super.onPause()
    }

    override fun onStop() {
        if (!isExiting) {
            pauseWebAudioAndView()
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!isExiting && !webViewDestroyed) {
            try {
                webView.resumeTimers()
                webView.onResume()
                webView.evaluateJavascript(
                    "try{window.__horizonResumeAudio&&window.__horizonResumeAudio();}catch(e){}",
                    null
                )
            } catch (_: Throwable) {
                // Ignore
            }
            hideSystemBars()
        }
    }

    override fun onDestroy() {
        val closingTask = isFinishing || isExiting
        destroyWebViewSafely()
        super.onDestroy()
        if (closingTask && !isChangingConfigurations) {
            mainHandler.postDelayed({
                Process.killProcess(Process.myPid())
                exitProcess(0)
            }, 80L)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isExiting) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, webView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}
