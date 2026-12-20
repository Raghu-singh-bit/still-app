package com.still.wellbeing

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var bridge: AndroidBridge
    private var splashOverlay: FrameLayout? = null
    private var isFirstResume = true
    private var webPageLoaded = false
    private var minSplashElapsed = false
    private var splashDismissed = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun loadAssetFont(path: String, fallback: Typeface): Typeface {
        return try {
            Typeface.createFromAsset(assets, path)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun buildSplashOverlay(): FrameLayout {
        val oledBlack = Color.parseColor("#09090B")
        val primaryWhite = Color.parseColor("#FAFAFA")
        val mutedZinc = Color.parseColor("#71717A")

        val latoLight = loadAssetFont("fonts/lato_light.ttf", Typeface.SANS_SERIF)
        val latoRegular = loadAssetFont("fonts/lato_regular.ttf", Typeface.SANS_SERIF)

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(oledBlack)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = true
            isFocusable = true
        }

        // Center brand stack: minimalist S-loop icon + "Still" wordmark
        val centerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val logoView = ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96))
        }

        val titleView = TextView(this).apply {
            text = "Still"
            typeface = latoLight
            setTextColor(primaryWhite)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            letterSpacing = 0.18f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }

        centerBox.addView(logoView)
        centerBox.addView(titleView)

        // Bottom signature: minimal small uppercase "RAGHAVENDRA"
        val signatureView = TextView(this).apply {
            text = "RAGHAVENDRA"
            typeface = latoRegular
            setTextColor(mutedZinc)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.42f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(42)
            }
        }

        overlay.addView(centerBox)
        overlay.addView(signatureView)

        // Subtle entrance motion for polish
        centerBox.alpha = 0f
        centerBox.translationY = dp(8).toFloat()
        centerBox.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(380L)
            .start()

        signatureView.alpha = 0f
        signatureView.animate()
            .alpha(1f)
            .setStartDelay(120L)
            .setDuration(420L)
            .start()

        return overlay
    }

    private fun maybeDismissSplash() {
        if (splashDismissed || !webPageLoaded || !minSplashElapsed) return
        splashDismissed = true
        val overlay = splashOverlay ?: return
        overlay.animate()
            .alpha(0f)
            .setDuration(280L)
            .withEndAction {
                overlay.visibility = View.GONE
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                splashOverlay = null
            }
            .start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val oledBlack = Color.parseColor("#09090B")
        window.statusBarColor = oledBlack
        window.navigationBarColor = oledBlack
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val rootContainer = FrameLayout(this).apply {
            setBackgroundColor(oledBlack)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            setBackgroundColor(oledBlack)
            overScrollMode = WebView.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                cacheMode = WebSettings.LOAD_DEFAULT
                textZoom = 100
            }

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    webPageLoaded = true
                    maybeDismissSplash()
                }
            }
            webChromeClient = WebChromeClient()
        }

        bridge = AndroidBridge(this, webView)
        webView.addJavascriptInterface(bridge, "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")

        val splash = buildSplashOverlay()
        splashOverlay = splash

        rootContainer.addView(webView)
        rootContainer.addView(splash)
        setContentView(rootContainer)

        // Keep splash visible briefly so logo + signature feel intentional, never sluggish
        mainHandler.postDelayed({
            minSplashElapsed = true
            maybeDismissSplash()
        }, 900L)

        // Safety cap so splash can never hang
        mainHandler.postDelayed({
            webPageLoaded = true
            minSplashElapsed = true
            maybeDismissSplash()
        }, 2500L)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ return window.handleAndroidBack ? window.handleAndroidBack() : 'EXIT'; })()"
                ) { result ->
                    if (result == null || result.contains("EXIT")) {
                        finish()
                    }
                }
            }
        })
    }

    override fun onPause() {
        if (::webView.isInitialized) {
            webView.onPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.onResume()
        }
        if (isFirstResume) {
            isFirstResume = false
            return
        }
        if (::webView.isInitialized) {
            webView.evaluateJavascript(
                "if (window.onAndroidResume) { window.onAndroidResume(); }",
                null
            )
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (::bridge.isInitialized) {
            bridge.shutdown()
        }
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }
}
