package com.still.wellbeing

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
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

        private val YOUTUBE_PACKAGES = setOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube",
            "app.revanced.android.youtube.extended"
        )

        private val HANDLE_REGEX = Regex("""@[A-Za-z0-9._-]{2,40}""")
        private val CLOCK_REGEX = Regex("""^\d{1,2}:\d{2}(:\d{2})?(\s*/\s*\d{1,2}:\d{2}(:\d{2})?)?$""")

        private val YT_SHORTS_ID_SUFFIXES = listOf(
            "reel_recycler",
            "reel_watch_fragment_root",
            "reel_player_page_container",
            "shorts_player_view"
        )
        private val YT_WATCH_ID_SUFFIXES = listOf(
            "watch_while_time_bar_view",
            "watch_metadata_cards",
            "comments_entry_point",
            "watch_player"
        )
        private val YT_CHANNEL_ID_SUFFIXES = listOf(
            "channel_name",
            "owner_text",
            "author",
            "channel_title"
        )
        private val YT_TITLE_ID_SUFFIXES = listOf(
            "title",
            "video_title"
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

        private val UI_CHROME_EXACT = setOf(
            "home", "shorts", "subscriptions", "you", "library", "search", "cast",
            "notifications", "subscribe", "subscribed", "share", "remix", "download",
            "clip", "save", "report", "comments", "live chat", "thanks", "join",
            "autoplay", "play video", "pause video", "previous video", "next video",
            "enter fullscreen", "exit fullscreen", "collapse", "more options",
            "hide controls", "captions", "settings", "skip", "sponsored", "ad",
            "premium", "youtube", "all", "new to you", "watched", "live", "mixes"
        )
    }

    private fun isYouTubePackage(pkg: String): Boolean =
        pkg in YOUTUBE_PACKAGES || (pkg.contains("youtube") && pkg != packageName)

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
        val isYt = isYouTubePackage(pkg)

        // 1. Short-form feed detection & Smart YouTube channel inspection
        var youtubeIsProductiveNow = false
        if (isYt || pkg == PKG_INSTAGRAM || pkg == PKG_SNAPCHAT) {
            val blockedShort = checkShortFormFeed(pkg, isYt, shortsMap)
            if (isYt && !blockedShort && ytCfg.enabled) {
                youtubeIsProductiveNow = inspectYouTubeChannel(pkg, ytCfg)
            }
        } else {
            cancelPendingYtIntervention()
            lastYtKey = ""
            lastYtTrackMs = 0L
        }

        // 2. Daily App Limit check (throttled per app so it stays light on battery)
        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            (pkg == lastCheckedPkg && now - lastLimitCheckMs > 15000L)
        ) {
            val matchingLimit = limits.firstOrNull {
                it.packageName == pkg || (isYt && it.packageName == PKG_YOUTUBE)
            }
            if (matchingLimit != null) {
                // Keep productive YouTube channels open for education even if YouTube has a daily limit
                val exemptEducationalYt = isYt &&
                    ytCfg.enabled &&
                    ytCfg.allowProductivePastLimit &&
                    (youtubeIsProductiveNow || lastYtVerdict == ChannelVerdict.PRODUCTIVE)

                if (!exemptEducationalYt) {
                    lastCheckedPkg = pkg
                    lastLimitCheckMs = now
                    enforceAppLimit(matchingLimit, actualPkg = pkg)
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

    private fun hasAnyViewIdSuffix(root: AccessibilityNodeInfo, pkg: String, suffixes: List<String>): Boolean {
        val ids = suffixes.map { "$pkg:id/$it" }
        return hasAnyViewId(root, ids)
    }

    private fun extractFirstTextBySuffix(root: AccessibilityNodeInfo, pkg: String, suffixes: List<String>): String {
        for (suffix in suffixes) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId("$pkg:id/$suffix")
            } catch (_: Exception) {
                null
            }
            val text = nodes?.firstOrNull { !it.text.isNullOrBlank() }?.text?.toString()?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return ""
    }

    private fun collectNodeStrings(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        maxNodes: Int = 220
    ) {
        if (node == null || out.size >= maxNodes) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty()) {
            out.add(txt)
        }
        val desc = node.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty() && desc != txt) {
            out.add(desc)
        }
        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= maxNodes) break
            collectNodeStrings(node.getChild(i), out, maxNodes)
        }
    }

    private fun isWatchPageOpen(root: AccessibilityNodeInfo, pkg: String, candidates: List<String>): Boolean {
        // 1. Direct watch-page view IDs (dynamic package prefix for official + ReVanced)
        if (hasAnyViewIdSuffix(root, pkg, YT_WATCH_ID_SUFFIXES)) {
            return true
        }

        // 2. Active expanded player height check (> 140dp distinguishes full watch player from miniplayer)
        val playerNodes = try {
            root.findAccessibilityNodeInfosByViewId("$pkg:id/player_view")
        } catch (_: Exception) {
            null
        }
        if (!playerNodes.isNullOrEmpty()) {
            val rect = Rect()
            for (pn in playerNodes) {
                pn.getBoundsInScreen(rect)
                if (rect.height() > dp(140)) return true
            }
        }

        // 3. Litho text/accessibility fallback: watch pages show Subscribe/Subscribed alongside Share/Comments/Save
        var hasSubscribe = false
        var hasWatchAction = false
        var hasGoToChannel = false

        for (raw in candidates) {
            val lower = raw.lowercase()
            if (lower == "subscribe" || lower == "subscribed" || lower.startsWith("subscribe to ")) {
                hasSubscribe = true
            }
            if (lower == "comments" || lower.startsWith("comments ") || lower == "share" || lower == "remix" || lower == "save" || lower == "download") {
                hasWatchAction = true
            }
            if (lower.startsWith("go to channel")) {
                hasGoToChannel = true
            }
        }
        return (hasSubscribe && hasWatchAction) || (hasGoToChannel && hasWatchAction)
    }

    private fun extractYouTubeMetadata(
        root: AccessibilityNodeInfo,
        pkg: String,
        candidates: List<String>
    ): Pair<String, String> {
        // 1. Try legacy resource IDs first (works on older YouTube layouts)
        var channel = extractFirstTextBySuffix(root, pkg, YT_CHANNEL_ID_SUFFIXES)
        var title = extractFirstTextBySuffix(root, pkg, YT_TITLE_ID_SUFFIXES)

        // 2. Litho fallback: parse modern accessibility descriptions & @handles
        if (channel.isBlank()) {
            // Pattern A: "Go to channel <Channel Name>"
            val goTo = candidates.firstOrNull {
                it.startsWith("Go to channel", ignoreCase = true)
            }
            if (goTo != null) {
                channel = goTo
                    .replace(Regex("(?i)^go to channel\\s*[:\\-–]?\\s*"), "")
                    .trim()
            }
        }

        if (channel.isBlank()) {
            // Pattern B: "Subscribe to <Channel Name>"
            val subTo = candidates.firstOrNull {
                it.startsWith("Subscribe to ", ignoreCase = true)
            }
            if (subTo != null) {
                channel = subTo
                    .replace(Regex("(?i)^subscribe to\\s+"), "")
                    .replace(Regex("(?i)\\.?$"), "")
                    .trim()
            }
        }

        if (channel.isBlank()) {
            // Pattern C: "@Handle" in watch-page metadata row (e.g. "@KumariYT 3.3K likes...")
            val handleHit = candidates.firstNotNullOfOrNull { HANDLE_REGEX.find(it)?.value }
            if (!handleHit.isNullOrBlank()) {
                channel = handleHit.trim()
            }
        }

        if (title.isBlank()) {
            // Pick the first substantive non-chrome string as the video title
            title = candidates.firstOrNull { text ->
                val lower = text.lowercase()
                text.length >= 10 &&
                    !text.startsWith("@") &&
                    !CLOCK_REGEX.matches(text) &&
                    lower !in UI_CHROME_EXACT &&
                    !lower.startsWith("go to channel") &&
                    !lower.startsWith("subscribe to ") &&
                    !lower.contains("likes") &&
                    !lower.contains("views") &&
                    !lower.contains("subscribers") &&
                    !lower.contains("comments") &&
                    !lower.startsWith("play ") &&
                    !lower.startsWith("pause ") &&
                    !lower.contains("double tap to") &&
                    !lower.contains("seek ") &&
                    !lower.contains("ago")
            }.orEmpty()
        }

        return channel.trim() to title.trim()
    }

    private fun inspectYouTubeChannel(pkg: String, cfg: SmartYouTubeConfig): Boolean {
        if (activeQuietOverlay != null) {
            return false
        }

        val root = rootInActiveWindow ?: return false
        val candidates = ArrayList<String>(128)
        collectNodeStrings(root, candidates, maxNodes = 220)

        // Only inspect when a video watch page is actually open (ignore Home / Search browsing)
        if (!isWatchPageOpen(root, pkg, candidates)) {
            cancelPendingYtIntervention()
            lastYtKey = ""
            lastYtTrackMs = 0L
            return false
        }

        val (channelName, videoTitle) = extractYouTubeMetadata(root, pkg, candidates)

        // If watch page is open but metadata hasn't finished rendering yet:
        // keep last verdict briefly unless Quiet Study Mode is enabled and we have at least one piece of text.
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

        // Persist today's productive vs unproductive YouTube watch time & last detected channel
        val now = System.currentTimeMillis()
        val ytPrefs = getSharedPreferences("still_yt_stats", Context.MODE_PRIVATE)
        val day = todayKey()
        val detectedLabel = channelName.ifBlank { videoTitle.take(36) }
        val editor = ytPrefs.edit()
            .putString("last_channel", detectedLabel)
            .putString("last_verdict", classification.verdict.name)

        if (lastYtTrackMs in 1 until now) {
            val deltaSec = ((now - lastYtTrackMs) / 1000L).coerceIn(0L, 15L)
            if (deltaSec > 0L) {
                val statKey = when (classification.verdict) {
                    ChannelVerdict.PRODUCTIVE -> "prod_sec_$day"
                    ChannelVerdict.UNPRODUCTIVE -> "unprod_sec_$day"
                    ChannelVerdict.NEUTRAL -> null
                }
                if (statKey != null) {
                    editor.putLong(statKey, ytPrefs.getLong(statKey, 0L) + deltaSec)
                }
            }
        }
        editor.apply()
        lastYtTrackMs = now

        val inspectionKey = "${channelName.lowercase()}|${videoTitle.take(32).lowercase()}"
        val snoozedUntil = snoozedKeysUntilMs[inspectionKey] ?: 0L
        if (now < snoozedUntil) {
            cancelPendingYtIntervention()
            return classification.verdict == ChannelVerdict.PRODUCTIVE
        }

        val triggerDelayMs = if (cfg.quietStudyMode || cfg.focusSessionActive) 1500L else 2500L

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
                        gentleBannerOnly = cfg.gentleBannerOnly,
                        delayMs = triggerDelayMs
                    )
                }
                return false
            }
            ChannelVerdict.NEUTRAL -> {
                if (cfg.quietStudyMode || cfg.focusSessionActive) {
                    if (inspectionKey != lastYtKey) {
                        lastYtKey = inspectionKey
                        scheduleQuietYouTubeIntervention(
                            channelName = channelName,
                            videoTitle = videoTitle,
                            reason = "Quiet Study Mode only allows educational channels",
                            inspectionKey = inspectionKey,
                            gentleBannerOnly = cfg.gentleBannerOnly,
                            delayMs = 1500L
                        )
                    }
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
        gentleBannerOnly: Boolean,
        delayMs: Long
    ) {
        cancelPendingYtIntervention()
        val runnable = Runnable {
            pendingYtRunnable = null
            val label = channelName.ifBlank { videoTitle.take(36).ifBlank { "Unclassified YouTube Video" } }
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
        mainHandler.postDelayed(runnable, delayMs)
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

    private fun checkShortFormFeed(pkg: String, isYt: Boolean, shortsMap: Map<String, ShortRule>): Boolean {
        val ruleId = when {
            isYt -> "yt_shorts"
            pkg == PKG_INSTAGRAM -> "ig_reels"
            pkg == PKG_SNAPCHAT -> "snap_spot"
            else -> return false
        }
        val rule = shortsMap[ruleId] ?: return false
        if (!rule.enabled) return false

        val root = rootInActiveWindow ?: return false
        val inShortFeed = when {
            isYt -> hasAnyViewIdSuffix(root, pkg, YT_SHORTS_ID_SUFFIXES)
            pkg == PKG_INSTAGRAM -> hasAnyViewId(root, IG_REELS_IDS)
            pkg == PKG_SNAPCHAT -> hasAnyViewId(root, SNAP_SPOTLIGHT_IDS)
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

        val feedLabel = when {
            isYt -> "YouTube Shorts"
            pkg == PKG_INSTAGRAM -> "Instagram Reels"
            else -> "Snapchat Spotlight"
        }
        showFloatingBanner("$feedLabel Blocked", "Returned to main feed · Stay present", "#34D399")
        return true
    }

    private fun enforceAppLimit(rule: LimitRule, actualPkg: String) {
        val usedMin = UsageStatsHelper.getTodayAppMinutes(this, actualPkg)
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
        if (pct >= 80 && warnedDateByPkg[actualPkg] != today) {
            warnedDateByPkg[actualPkg] = today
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
