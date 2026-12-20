package com.still.wellbeing

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat

class LockOverlayActivity : AppCompatActivity() {

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private fun loadFont(path: String, fallback: Typeface): Typeface {
        return try {
            Typeface.createFromAsset(assets, path)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun goHome() {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(homeIntent)
        finish()
    }

    private fun pauseBackgroundAudio() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val now = SystemClock.uptimeMillis()
        try {
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener {}
                .build()
            am.requestAudioFocus(req)
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pauseBackgroundAudio()

        val oledBlack = Color.parseColor("#09090B")
        val surface = Color.parseColor("#131316")
        val hairline = Color.parseColor("#27272A")
        val primary = Color.parseColor("#FAFAFA")
        val muted = Color.parseColor("#A1A1AA")
        val dim = Color.parseColor("#71717A")

        window.statusBarColor = oledBlack
        window.navigationBarColor = oledBlack
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val appName = intent.getStringExtra("app_name") ?: "This app"
        val appCode = intent.getStringExtra("app_code") ?: "ST"
        val usedMin = intent.getIntExtra("used_min", 30)
        val limitMin = intent.getIntExtra("limit_min", 30)

        val sansReg = loadFont("fonts/lato_regular.ttf", Typeface.SANS_SERIF)
        val sansSemi = loadFont("fonts/lato_semibold.ttf", Typeface.DEFAULT_BOLD)
        val monoMed = loadFont("fonts/noto_mono_medium.ttf", Typeface.MONOSPACE)

        val root = FrameLayout(this).apply {
            setBackgroundColor(oledBlack)
            setPadding(dp(28), dp(48), dp(28), dp(36))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = TextView(this).apply {
            text = "STILL GUARDRAIL"
            typeface = sansSemi
            setTextColor(dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.22f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
        }

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val badgeBg = GradientDrawable().apply {
            setColor(surface)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), hairline)
        }
        val badge = TextView(this).apply {
            text = appCode
            typeface = sansSemi
            setTextColor(dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            background = badgeBg
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68)).apply {
                bottomMargin = dp(22)
            }
        }

        val title = TextView(this).apply {
            text = "$appName paused"
            typeface = sansSemi
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

        val copy = TextView(this).apply {
            text = "You planned to pause $appName after ${limitMin}m today. Your daily allowance resets at midnight."
            typeface = sansReg
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                dp(270),
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(24)
            }
        }

        val pillBg = GradientDrawable().apply {
            setColor(surface)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), hairline)
        }
        val statsPill = TextView(this).apply {
            text = "Used today: ${usedMin}m / ${limitMin}m"
            typeface = monoMed
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = pillBg
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        center.addView(badge)
        center.addView(title)
        center.addView(copy)
        center.addView(statsPill)

        val btnBg = GradientDrawable().apply {
            setColor(primary)
            cornerRadius = dp(16).toFloat()
        }
        val homeBtn = Button(this).apply {
            text = "Return Home"
            isAllCaps = false
            typeface = sansSemi
            setTextColor(oledBlack)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = btnBg
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(52),
                Gravity.BOTTOM
            )
            setOnClickListener { goHome() }
        }

        root.addView(header)
        root.addView(center)
        root.addView(homeBtn)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                goHome()
            }
        })
    }
}
