package com.still.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class QuietOverlayManager(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var activeView: View? = null

    fun showQuietYouTubePrompt(
        channelName: String,
        reason: String,
        onBackToStudy: () -> Unit,
        onMarkProductive: () -> Unit
    ) {
        if (!Settings.canDrawOverlays(context)) return
        dismiss()

        val dp = { value: Int ->
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value.toFloat(),
                context.resources.displayMetrics
            ).toInt()
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E60B0D10"))
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14171D"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#252B36"))
            }
        }

        val badge = TextView(context).apply {
            text = "QUIET FOCUS PAUSE"
            setTextColor(Color.parseColor("#10B981"))
            textSize = 11f
            letterSpacing = 0.12f
        }

        val heading = TextView(context).apply {
            text = if (channelName.isNotBlank()) channelName else "Distracting Video Detected"
            setTextColor(Color.WHITE)
            textSize = 20f
            setPadding(0, dp(8), 0, dp(6))
        }

        val subtitle = TextView(context).apply {
            text = "$reason. Keep YouTube quiet and focused on learning."
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 14f
            setPadding(0, 0, 0, dp(20))
        }

        val primaryBtn = TextView(context).apply {
            text = "Back to Study"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0B0D10"))
            textSize = 15f
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                dismiss()
                onBackToStudy()
            }
        }

        val secondaryBtn = TextView(context).apply {
            text = if (channelName.isNotBlank()) "Mark \"$channelName\" as Productive" else "Allow This Video"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#10B981"))
            textSize = 14f
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener {
                dismiss()
                onMarkProductive()
            }
        }

        card.addView(badge)
        card.addView(heading)
        card.addView(subtitle)
        card.addView(primaryBtn)
        card.addView(secondaryBtn)
        root.addView(card)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        try {
            windowManager.addView(root, params)
            activeView = root
        } catch (_: Exception) {
            activeView = null
        }
    }

    fun dismiss() {
        activeView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        activeView = null
    }
}
