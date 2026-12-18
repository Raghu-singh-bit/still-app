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
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StillAccessibilityService : AccessibilityService() {

    private data class ShortRule(val id: String, val enabled: Boolean, val allowanceMin: Int)
    private data class LimitRule(val packageName: String, val name: String, val code: String, val limitMin: Int)
    private data class SmartYouTubeConfig(
        val enabled: Boolean = true,
        val quietStudyMode: Boolean = false,
        val gentleBannerOnly: Boolean = false,
        val allowProductivePastLimit: Boolean = true,
        val whitelist: Set<String> = emptySet(),
        val blacklist: Set<String> = emptySet(),
        val focusSessionActive: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastShortsActionMs = 0L
    private var lastLimitCheckMs = 0L
    private var lastCheckedPkg = ""
    private var activeBannerView: View? = null
    private var activeQuietOverlay: View? = null

    private val warnedDateByPkg = HashMap<String, String>()
    private val shortsSecondsToday = HashMap<String, Long>()
    private var shortsDayKey = ""
    private var lastShortTickMs = 0L

    // Smart YouTube tracking state
    private var pendingYtRunnable: Runnable? = null
    private var lastYtKey = ""
    private var lastYtVerdict = ChannelVerdict.NEUTRAL
    private var lastYtTrackMs = 0L
    private val snoozedKeysUntilMs = HashMap<String, Long>()

    companion object {
        private const val PKG_YOUTUBE = "com.google.android.youtube"
        private const val PKG_INSTAGRAM = "com.instagram.android"
        private const val PKG_SNAPCHAT = "com.snapchat.android"

        private val YT_SHORTS_IDS = listOf(
            "com.google.android.youtube:id/reel_recycler",
            "com.google.android.youtube:id/reel_watch_fragment_root",
            "com.google.android.youtube:id/reel_player_page_container",
            "com.google.android.youtube:id/shorts_player_view"
        )
        private val YT_CHANNEL_IDS = listOf(
            "com.google.android.youtube:id/channel_name",
            "com.google.android.youtube:id/owner_text",
            "com.google.android.youtube:id/author",
            "com.google.android.youtube:id/channel_title"
        )
        private val YT_TITLE_IDS = listOf(
            "com.google.android.youtube:id/title",
            "com.google.android.youtube:id/video_title"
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

    private fun loadFont(path: String, fallback: Typeface): Typeface {
        return try {
            Typeface.createFromAsset(assets, path)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun loadRules(): Triple<Map<String, ShortRule>, List<LimitRule>, SmartYouTubeConfig> {
        val prefs = getSharedPreferences("still_app_state", Context.MODE_PRIVATE)
        val ytPrefs = getSharedPreferences("still_yt_stats", Context.MODE_PRIVATE)
        val raw = prefs.getString("state_v1", "") ?: ""
        val shorts = HashMap<String, ShortRule>()
        val limits = ArrayList<LimitRule>()
        val nativeExtraWhitelist = ytPrefs.getStringSet("native_whitelist", emptySet()) ?: emptySet()

        var ytCfg = SmartYouTubeConfig(whitelist = nativeExtraWhitelist)
        if (raw.isBlank()) return Triple(shorts, limits, ytCfg)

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
            val ytObj = root.optJSONObject("smartYouTube")
            val focusActive = root.optBoolean("sessionActive", false)
            if (ytObj != null) {
                val wl = HashSet<String>(nativeExtraWhitelist)
                val wlArr = ytObj.optJSONArray("whitelist")
                if (wlArr != null) {
                    for (i in 0 until wlArr.length()) {
                        val ch = wlArr.optString(i, "").trim()
                        if (ch.isNotEmpty()) wl.add(ch)
                    }
                }
                val bl = HashSet<String>()
                val blArr = ytObj.optJSONArray("blacklist")
                if (blArr != null) {
                    for (i in 0 until blArr.length()) {
                        val ch = blArr.optString(i, "").trim()
                        if (ch.isNotEmpty()) bl.add(ch)
                    }
                }
                ytCfg = SmartYouTubeConfig(
                    enabled = ytObj.optBoolean("enabled", true),
                    quietStudyMode = ytObj.optBoolean("quietStudyMode", false),
                    gentleBannerOnly = ytObj.optBoolean("gentleBannerOnly", false),
                    allowProductivePastLimit = ytObj.optBoolean("allowProductivePastLimit", true),
                    whitelist = wl,
                    blacklist = bl,
                    focusSessionActive = focusActive
                )
            }
        } catch (_: Exception) {
        }
        return Triple(shorts, limits, ytCfg)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return

        val (shortsMap, limits, ytCfg) = loadRules()

        // 1. Short-form feed detection & Smart YouTube channel inspection
        var youtubeIsProductiveNow = false
        if (pkg == PKG_YOUTUBE || pkg == PKG_INSTAGRAM || pkg == PKG_SNAPCHAT) {
            val blockedShort = checkShortFormFeed(pkg, shortsMap)
            if (pkg == PKG_YOUTUBE && !blockedShort && ytCfg.enabled) {
                youtubeIsProductiveNow = inspectYouTubeChannel(ytCfg)
            }
        } else {
            cancelPendingYtIntervention()
            lastYtTrackMs = 0L
        }

        // 2. Daily App Limit check (throttled per app so it stays light on battery)
        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            (pkg == lastCheckedPkg && now - lastLimitCheckMs > 15000L)
        ) {
            val matchingLimit = limits.firstOrNull { it.packageName == pkg }
            if (matchingLimit != null) {
                // Keep productive YouTube channels open for education even if YouTube has a daily limit
                val exemptEducationalYt = pkg == PKG_YOUTUBE &&
                    ytCfg.enabled &&
                    ytCfg.allowProductivePastLimit &&
                    (youtubeIsProductiveNow || lastYtVerdict == ChannelVerdict.PRODUCTIVE)

                if (!exemptEducationalYt) {
                    lastCheckedPkg = pkg
                    lastLimitCheckMs = now
                    enforceAppLimit(matchingLimit)
                }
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

    private fun extractFirstText(root: AccessibilityNodeInfo, ids: List<String>): String {
        for (id in ids) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId(id)
            } catch (_: Exception) {
                null
            }
            val text = nodes?.firstOrNull { !it.text.isNullOrBlank() }?.text?.toString()?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return ""
    }

    private fun inspectYouTubeChannel(cfg: SmartYouTubeConfig): Boolean {
        val root = rootInActiveWindow ?: return false
        val channelName = extractFirstText(root, YT_CHANNEL_IDS)
        val videoTitle = extractFirstText(root, YT_TITLE_IDS)

        if (channelName.isBlank() && videoTitle.isBlank()) {
            return lastYtVerdict == ChannelVerdict.PRODUCTIVE
        }

        val classification = YouTubeChannelClassifier.classify(
            channelName = channelName,
            videoTitle = videoTitle,
            whitelist = cfg.whitelist,
            blacklist = cfg.blacklist
        )
        lastYtVerdict = classification.verdict

        // Persist today's productive vs unproductive YouTube watch time
        val now = System.currentTimeMillis()
        val ytPrefs = getSharedPreferences("still_yt_stats", Context.MODE_PRIVATE)
        val day = todayKey()
        if (lastYtTrackMs in 1 until now) {
            val deltaSec = ((now - lastYtTrackMs) / 1000L).coerceIn(0L, 15L)
            if (deltaSec > 0L) {
                val statKey = if (classification.verdict == ChannelVerdict.PRODUCTIVE) {
                    "prod_sec_$day"
                } else if (classification.verdict == ChannelVerdict.UNPRODUCTIVE) {
                    "unprod_sec_$day"
                } else {
                    null
                }
                if (statKey != null) {
                    ytPrefs.edit()
                        .putLong(statKey, ytPrefs.getLong(statKey, 0L) + deltaSec)
                        .putString("last_channel", channelName.ifBlank { videoTitle.take(36) })
                        .putString("last_verdict", classification.verdict.name)
                        .apply()
                }
            }
        }
        lastYtTrackMs = now

        val inspectionKey = "$channelName|$videoTitle"
        val snoozedUntil = snoozedKeysUntilMs[inspectionKey] ?: 0L
        if (now < snoozedUntil) {
            cancelPendingYtIntervention()
            return classification.verdict == ChannelVerdict.PRODUCTIVE
        }

        when (classification.verdict) {
            ChannelVerdict.PRODUCTIVE -> {
                cancelPendingYtIntervention()
                dismissQuietOverlay()
                return true
            }
            ChannelVerdict.UNPRODUCTIVE -> {
                if (inspectionKey != lastYtKey) {
                    lastYtKey = inspectionKey
                    scheduleQuietYouTubeIntervention(
                        channelName = channelName,
                        videoTitle = videoTitle,
                        reason = classification.reason,
                        inspectionKey = inspectionKey,
                        gentleBannerOnly = cfg.gentleBannerOnly
                    )
                }
                return false
            }
            ChannelVerdict.NEUTRAL -> {
                if ((cfg.quietStudyMode || cfg.focusSessionActive) && inspectionKey != lastYtKey) {
                    lastYtKey = inspectionKey
                    scheduleQuietYouTubeIntervention(
                        channelName = channelName,
                        videoTitle = videoTitle,
                        reason = "Quiet Study Mode only allows educational channels",
                        inspectionKey = inspectionKey,
                        gentleBannerOnly = cfg.gentleBannerOnly
                    )
                } else {
                    cancelPendingYtIntervention()
                }
                return false
            }
        }
    }

    private fun scheduleQuietYouTubeIntervention(
        channelName: String,
        videoTitle: String,
        reason: String,
        inspectionKey: String,
        gentleBannerOnly: Boolean
    ) {
        cancelPendingYtIntervention()
        val runnable = Runnable {
            val label = channelName.ifBlank { videoTitle.take(32).ifBlank { "This YouTube video" } }
            if (gentleBannerOnly) {
                showFloatingBanner(
                    "Quiet Focus Nudge",
                    "$label · $reason",
                    "#F59E0B"
                )
            } else {
                showQuietYouTubeOverlay(
                    channelName = channelName,
                    displayTitle = label,
                    reason = reason,
                    inspectionKey = inspectionKey
                )
            }
        }
        pendingYtRunnable = runnable
        // 3-second quiet grace delay so accidental taps aren't interrupted
        mainHandler.postDelayed(runnable, 3000L)
    }

    private fun cancelPendingYtIntervention() {
        pendingYtRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingYtRunnable = null
    }

    private fun saveChannelToWhitelist(channelName: String) {
        val clean = channelName.trim()
        if (clean.isEmpty()) return

        val ytPrefs = getSharedPreferences("still_yt_stats", Context.MODE_PRIVATE)
        val existing = HashSet(ytPrefs.getStringSet("native_whitelist", emptySet()) ?: emptySet())
        existing.add(clean)
        ytPrefs.edit().putStringSet("native_whitelist", existing).apply()

        // Also update state_v1 JSON directly so WebView UI sees it immediately
        val prefs = getSharedPreferences("still_app_state", Context.MODE_PRIVATE)
        val raw = prefs.getString("state_v1", "") ?: ""
        if (raw.isNotBlank()) {
            try {
                val root = JSONObject(raw)
                val ytObj = root.optJSONObject("smartYouTube") ?: JSONObject()
                val arr = ytObj.optJSONArray("whitelist") ?: JSONArray()
                var exists = false
                for (i in 0 until arr.length()) {
                    if (arr.optString(i).equals(clean, ignoreCase = true)) {
                        exists = true
                        break
                    }
                }
                if (!exists) {
                    arr.put(clean)
                    ytObj.put("whitelist", arr)
                    root.put("smartYouTube", ytObj)
                    prefs.edit().putString("state_v1", root.toString()).apply()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun showQuietYouTubeOverlay(
        channelName: String,
        displayTitle: String,
        reason: String,
        inspectionKey: String
    ) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(this)) {
                showFloatingBanner("Quiet YouTube Guard", "$displayTitle · $reason", "#F59E0B")
                return@post
            }

            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            removeQuietOverlaySafe(wm)

            val oledBlack = Color.parseColor("#EB09090B")
            val surface = Color.parseColor("#131316")
            val hairline = Color.parseColor("#27272A")
            val primary = Color.parseColor("#FAFAFA")
            val muted = Color.parseColor("#A1A1AA")
            val emerald = Color.parseColor("#34D399")

            val sansReg = loadFont("fonts/lato_regular.ttf", Typeface.SANS_SERIF)
            val sansSemi = loadFont("fonts/lato_semibold.ttf", Typeface.DEFAULT_BOLD)

            val rootLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(oledBlack)
                setPadding(dp(24), dp(24), dp(24), dp(24))
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(22), dp(22), dp(18))
                background = GradientDrawable().apply {
                    setColor(surface)
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), hairline)
                }
            }

            val badge = TextView(this).apply {
                text = "QUIET YOUTUBE GUARD"
                typeface = sansSemi
                setTextColor(emerald)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                letterSpacing = 0.16f
            }

            val titleTv = TextView(this).apply {
                text = displayTitle
                typeface = sansSemi
                setTextColor(primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setPadding(0, dp(8), 0, dp(6))
            }

            val copyTv = TextView(this).apply {
                text = "$reason. Stay focused, or mark this channel as educational if you're using it to study."
                typeface = sansReg
                setTextColor(muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, 0, 0, dp(18))
            }

            val backBtn = TextView(this).apply {
                text = "Back to Study"
                typeface = sansSemi
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#09090B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(16), dp(13), dp(16), dp(13))
                background = GradientDrawable().apply {
                    setColor(primary)
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener {
                    removeQuietOverlaySafe(wm)
                    lastYtKey = ""
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }

            val markBtn = TextView(this).apply {
                text = if (channelName.isNotBlank()) "Mark \"$channelName\" as Productive" else "Allow as Educational"
                typeface = sansSemi
                gravity = Gravity.CENTER
                setTextColor(emerald)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1A34D399"))
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.parseColor("#4D34D399"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10)
                }
                setOnClickListener {
                    if (channelName.isNotBlank()) {
                        saveChannelToWhitelist(channelName)
                    } else {
                        snoozedKeysUntilMs[inspectionKey] = System.currentTimeMillis() + 30 * 60_000L
                    }
                    lastYtVerdict = ChannelVerdict.PRODUCTIVE
                    lastYtKey = ""
                    removeQuietOverlaySafe(wm)
                    showFloatingBanner("Marked Productive", "$displayTitle added to study channels", "#34D399")
                }
            }

            val snoozeBtn = TextView(this).apply {
                text = "Allow 5 minutes"
                typeface = sansReg
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#71717A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), dp(12), dp(12), dp(4))
                setOnClickListener {
                    snoozedKeysUntilMs[inspectionKey] = System.currentTimeMillis() + 5 * 60_000L
                    removeQuietOverlaySafe(wm)
                }
            }

            card.addView(badge)
            card.addView(titleTv)
            card.addView(copyTv)
            card.addView(backBtn)
            card.addView(markBtn)
            card.addView(snoozeBtn)
            rootLayout.addView(card)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            try {
                wm.addView(rootLayout, params)
                activeQuietOverlay = rootLayout
            } catch (_: Exception) {
                activeQuietOverlay = null
            }
        }
    }

    private fun dismissQuietOverlay() {
        mainHandler.post {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            removeQuietOverlaySafe(wm)
        }
    }

    private fun removeQuietOverlaySafe(wm: WindowManager) {
        val view = activeQuietOverlay ?: return
        activeQuietOverlay = null
        try {
            wm.removeView(view)
        } catch (_: Exception) {
        }
    }

    private fun checkShortFormFeed(pkg: String, shortsMap: Map<String, ShortRule>): Boolean {
        val ruleId = when (pkg) {
            PKG_YOUTUBE -> "yt_shorts"
            PKG_INSTAGRAM -> "ig_reels"
            PKG_SNAPCHAT -> "snap_spot"
            else -> return false
        }
        val rule = shortsMap[ruleId] ?: return false
        if (!rule.enabled) return false

        val root = rootInActiveWindow ?: return false
        val inShortFeed = when (pkg) {
            PKG_YOUTUBE -> hasAnyViewId(root, YT_SHORTS_IDS)
            PKG_INSTAGRAM -> hasAnyViewId(root, IG_REELS_IDS)
            PKG_SNAPCHAT -> hasAnyViewId(root, SNAP_SPOTLIGHT_IDS)
            else -> false
        }
        if (!inShortFeed) return false

        val now = System.currentTimeMillis()
        val day = todayKey()
        if (shortsDayKey != day) {
            shortsDayKey = day
            shortsSecondsToday.clear()
        }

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
                return true
            }
        }

        if (now - lastShortsActionMs < 1400L) return true
        lastShortsActionMs = now

        cancelPendingYtIntervention()
        performGlobalAction(GLOBAL_ACTION_BACK)

        val feedLabel = when (pkg) {
            PKG_YOUTUBE -> "YouTube Shorts"
            PKG_INSTAGRAM -> "Instagram Reels"
            else -> "Snapchat Spotlight"
        }
        showFloatingBanner("$feedLabel Blocked", "Returned to main feed · Stay present", "#34D399")
        return true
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
        cancelPendingYtIntervention()
        dismissQuietOverlay()
    }

    override fun onDestroy() {
        cancelPendingYtIntervention()
        mainHandler.removeCallbacksAndMessages(null)
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            removeBannerSafe(wm)
            removeQuietOverlaySafe(wm)
        }
        super.onDestroy()
    }
}
