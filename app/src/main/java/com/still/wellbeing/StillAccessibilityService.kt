package com.still.wellbeing

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StillAccessibilityService : AccessibilityService() {

    private data class ShortRule(val id: String, val enabled: Boolean, val allowanceMin: Int)
    private data class LimitRule(val packageName: String, val name: String, val code: String, val limitMin: Int)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastShortsActionMs = 0L
    private var lastLimitCheckMs = 0L
    private var lastCheckedPkg = ""
    private var activeBannerView: View? = null

    private val warnedDateByPkg = HashMap<String, String>()
    private val shortsSecondsToday = HashMap<String, Long>()
    private var shortsDayKey = ""
    private var lastShortTickMs = 0L

    companion object {
        private const val PKG_YOUTUBE = "com.google.android.youtube"
        private const val PKG_INSTAGRAM = "com.instagram.android"
        private const val PKG_SNAPCHAT = "com.snapchat.android"

        // Known view IDs for short-form players (kept easy to update if apps rename IDs)
        private val YT_SHORTS_IDS = listOf(
            "com.google.android.youtube:id/reel_recycler",
            "com.google.android.youtube:id/reel_watch_fragment_root",
            "com.google.android.youtube:id/reel_player_page_container",
            "com.google.android.youtube:id/shorts_player_view"
        )
        private val IG_REELS_IDS = listOf(
            "com.instagram.android:id/clips_viewer_view_pager",
            "com.instagram.android:id/clips_viewer_root",
            "com.instagram.android:id/clips_video_container"
        )
        private val SNAP_SPOTLIGHT_IDS = listOf(
            "com.snapchat.android:id/spotlight_view_pager",
            "com.snapchat.android:id/spotlight_feed_container"
        )
    }

    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun loadRules(): Pair<Map<String, ShortRule>, List<LimitRule>> {
        val prefs = getSharedPreferences("still_app_state", Context.MODE_PRIVATE)
        val raw = prefs.getString("state_v1", "") ?: ""
        val shorts = HashMap<String, ShortRule>()
        val limits = ArrayList<LimitRule>()
        if (raw.isBlank()) return shorts to limits

        try {
            val root = JSONObject(raw)
            val sArr = root.optJSONArray("shorts")
            if (sArr != null) {
                for (i in 0 until sArr.length()) {
                    val o = sArr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    if (id.isNotEmpty()) {
                        shorts[id] = ShortRule(
                            id = id,
                            enabled = o.optBoolean("enabled", false),
                            allowanceMin = o.optInt("allowanceMin", 0)
                        )
                    }
                }
            }
            val lArr = root.optJSONArray("limits")
            if (lArr != null) {
                for (i in 0 until lArr.length()) {
                    val o = lArr.optJSONObject(i) ?: continue
                    val pkg = o.optString("packageName", "")
                    val limitMin = o.optInt("limitMin", 0)
                    if (pkg.isNotEmpty() && limitMin > 0) {
                        limits.add(
                            LimitRule(
                                packageName = pkg,
                                name = o.optString("name", pkg),
                                code = o.optString("code", "ST"),
                                limitMin = limitMin
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return shorts to limits
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return

        val (shortsMap, limits) = loadRules()

        // 1. Short-form feed detection (YouTube Shorts, Instagram Reels, Snapchat Spotlight)
        if (pkg == PKG_YOUTUBE || pkg == PKG_INSTAGRAM || pkg == PKG_SNAPCHAT) {
            checkShortFormFeed(pkg, shortsMap)
        }

        // 2. Daily App Limit check (throttled per app so it stays light on battery)
        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            (pkg == lastCheckedPkg && now - lastLimitCheckMs > 15000L)
        ) {
            val matchingLimit = limits.firstOrNull { it.packageName == pkg }
            if (matchingLimit != null) {
                lastCheckedPkg = pkg
                lastLimitCheckMs = now
                enforceAppLimit(matchingLimit)
            }
        }
    }

    private fun hasAnyViewId(root: AccessibilityNodeInfo, ids: List<String>): Boolean {
        for (id in ids) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId(id)
            } catch (_: Exception) {
                null
            }
            if (!nodes.isNullOrEmpty()) return true
        }
        return false
    }

    private fun checkShortFormFeed(pkg: String, shortsMap: Map<String, ShortRule>) {
        val ruleId = when (pkg) {
            PKG_YOUTUBE -> "yt_shorts"
            PKG_INSTAGRAM -> "ig_reels"
            PKG_SNAPCHAT -> "snap_spot"
            else -> return
        }
        val rule = shortsMap[ruleId] ?: return
        if (!rule.enabled) return

        val root = rootInActiveWindow ?: return
        val inShortFeed = when (pkg) {
            PKG_YOUTUBE -> hasAnyViewId(root, YT_SHORTS_IDS)
            PKG_INSTAGRAM -> hasAnyViewId(root, IG_REELS_IDS)
            PKG_SNAPCHAT -> hasAnyViewId(root, SNAP_SPOTLIGHT_IDS)
            else -> false
        }
        if (!inShortFeed) return

        val now = System.currentTimeMillis()
        val day = todayKey()
        if (shortsDayKey != day) {
            shortsDayKey = day
            shortsSecondsToday.clear()
        }

        // Accumulate elapsed seconds if user has a non-zero allowance
        if (rule.allowanceMin > 0) {
            val deltaSec = if (lastShortTickMs in 1 until now && (now - lastShortTickMs) < 5000L) {
                (now - lastShortTickMs) / 1000L
            } else {
                1L
            }
            lastShortTickMs = now
            val usedSec = (shortsSecondsToday[ruleId] ?: 0L) + deltaSec
            shortsSecondsToday[ruleId] = usedSec
            if (usedSec < rule.allowanceMin * 60L) {
                return
            }
        }

        // Debounce back navigation so we don't exit the host app completely
        if (now - lastShortsActionMs < 1400L) return
        lastShortsActionMs = now

        performGlobalAction(GLOBAL_ACTION_BACK)

        val feedLabel = when (pkg) {
            PKG_YOUTUBE -> "YouTube Shorts"
            PKG_INSTAGRAM -> "Instagram Reels"
            else -> "Snapchat Spotlight"
        }
        showFloatingBanner("$feedLabel Blocked", "Returned to main feed · Stay present", "#34D399")
    }

    private fun enforceAppLimit(rule: LimitRule) {
        val usedMin = UsageStatsHelper.getTodayAppMinutes(this, rule.packageName)
        if (usedMin >= rule.limitMin) {
            val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("app_name", rule.name)
                putExtra("app_code", rule.code)
                putExtra("used_min", usedMin)
                putExtra("limit_min", rule.limitMin)
            }
            startActivity(lockIntent)
            return
        }

        val pct = (usedMin * 100) / rule.limitMin
        val today = todayKey()
        if (pct >= 80 && warnedDateByPkg[rule.packageName] != today) {
            warnedDateByPkg[rule.packageName] = today
            val rem = (rule.limitMin - usedMin).coerceAtLeast(1)
            showFloatingBanner(
                "80% Daily Limit Reached",
                "${rem}m remaining on ${rule.name} today",
                "#F59E0B"
            )
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private fun showFloatingBanner(title: String, desc: String, accentHex: String) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "$title — $desc", Toast.LENGTH_SHORT).show()
                return@post
            }

            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            removeBannerSafe(wm)

            val accent = Color.parseColor(accentHex)
            val cardBg = GradientDrawable().apply {
                setColor(Color.parseColor("#F2131316"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), accent)
            }

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }

            val titleTv = TextView(this).apply {
                text = title
                setTextColor(Color.parseColor("#FAFAFA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            }
            val descTv = TextView(this).apply {
                text = desc
                setTextColor(Color.parseColor("#A1A1AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }
            container.addView(titleTv)
            container.addView(descTv)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(48)
                horizontalMargin = 0.04f
            }

            try {
                wm.addView(container, params)
                activeBannerView = container
                mainHandler.postDelayed({ removeBannerSafe(wm) }, 3200L)
            } catch (_: Exception) {
                Toast.makeText(this, "$title — $desc", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun removeBannerSafe(wm: WindowManager) {
        val view = activeBannerView ?: return
        activeBannerView = null
        try {
            wm.removeView(view)
        } catch (_: Exception) {
        }
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) removeBannerSafe(wm)
        super.onDestroy()
    }
}
