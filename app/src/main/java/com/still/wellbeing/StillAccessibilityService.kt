package com.still.wellbeing

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class StillAccessibilityService : AccessibilityService() {

    private data class ShortRule(val id: String, val enabled: Boolean, val allowanceMin: Int)
    private data class LimitRule(val packageName: String, val name: String, val code: String, val limitMin: Int)
    private data class SmartYouTubeConfig(
        val enabled: Boolean = true,
        val quietStudyMode: Boolean = false,
        val gentleBannerOnly: Boolean = false,
        val allowProductivePastLimit: Boolean = true,
        val normalizedWhitelist: Set<String> = emptySet(),
        val normalizedBlacklist: Set<String> = emptySet(),
        val focusSessionActive: Boolean = false
    )

    private data class CachedRules(
        val shorts: Map<String, ShortRule> = emptyMap(),
        val limitsByPkg: Map<String, LimitRule> = emptyMap(),
        val ytCfg: SmartYouTubeConfig = SmartYouTubeConfig()
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    // Cached state (reloaded ONLY when state_v1 or native_whitelist actually change)
    @Volatile
    private var cachedRules = CachedRules()
    @Volatile
    private var screenInteractive = true
    @Volatile
    private var currentForegroundPkg = ""

    private lateinit var appStatePrefs: SharedPreferences
    private lateinit var ytStatsPrefs: SharedPreferences
    private var prefsRegistered = false
    private var screenReceiverRegistered = false

    // Cached fonts (loaded once on service connect)
    private var fontSansReg: Typeface = Typeface.SANS_SERIF
    private var fontSansSemi: Typeface = Typeface.DEFAULT_BOLD

    // Thread-safe throttling & usage limit caches
    private var lastShortsActionMs = 0L
    private var lastYtInspectMs = 0L
    private var lastShortCheckMs = 0L
    private var lastLockLaunchMs = 0L
    private val lastLimitQueryMsByPkg = ConcurrentHashMap<String, Long>()
    private val lastKnownMinutesByPkg = ConcurrentHashMap<String, Int>()
    private val warnedDateByPkg = ConcurrentHashMap<String, String>()

    // Active overlay views
    private var activeBannerView: View? = null
    private var activeQuietOverlay: View? = null

    // Shorts allowance tracking
    private val shortsSecondsToday = HashMap<String, Long>()
    private var shortsDayKey = ""
    private var lastShortTickMs = 0L

    // Smart YouTube state + RAM-buffered watch-time stats
    private var pendingYtRunnable: Runnable? = null
    private var closingVideoUntilMs = 0L
    private var lastYtKey = ""
    private var lastClassifiedKey = ""
    private var lastClassification = ChannelClassification(ChannelVerdict.NEUTRAL, "")
    private var lastYtVerdict = ChannelVerdict.NEUTRAL
    private var lastYtTrackMs = 0L
    private var pendingProdSec = 0L
    private var pendingUnprodSec = 0L
    private var pendingLastChannel = ""
    private var pendingLastVerdict = ""
    private var lastStatsFlushMs = 0L
    private val snoozedKeysUntilMs = HashMap<String, Long>()

    // Audio focus hold used to permanently pause YouTube/ReVanced playback (AUDIOFOCUS_GAIN prevents auto-resume)
    private var heldAudioFocusRequest: AudioFocusRequest? = null

    private val prefChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // Ignore watch-time stat flushes (prod_sec_*, unprod_sec_*, last_channel, last_verdict)
        if (key == "state_v1" || key == "native_whitelist") {
            reloadRulesFromPrefs()
        }
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    cancelPendingYtIntervention()
                    dismissQuietOverlay()
                    flushBufferedYouTubeStats(force = true)
                    lastYtKey = ""
                    lastYtVerdict = ChannelVerdict.NEUTRAL
                    lastYtTrackMs = 0L
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                }
            }
        }
    }

    companion object {
        private const val PKG_YOUTUBE = "com.google.android.youtube"
        private const val PKG_INSTAGRAM = "com.instagram.android"
        private const val PKG_SNAPCHAT = "com.snapchat.android"

        private val YOUTUBE_PACKAGES = setOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube",
            "app.revanced.android.youtube.extended",
            "app.morphe.android.youtube"
        )

        private val HANDLE_REGEX = Regex("""@[A-Za-z0-9._-]{2,40}""")
        private val CLOCK_REGEX = Regex("""^\d{1,2}:\d{2}(:\d{2})?(\s*/\s*\d{1,2}:\d{2}(:\d{2})?)?$""")
        private val GO_TO_CHANNEL_PREFIX = Regex("(?i)^go to channel\\s*[:\\-–]?\\s*")
        private val SUBSCRIBE_TO_PREFIX = Regex("(?i)^subscribe to\\s+")

        private val YT_SHORTS_ID_SUFFIXES = arrayOf(
            "reel_recycler",
            "reel_watch_fragment_root",
            "reel_player_page_container",
            "shorts_player_view"
        )
        private val YT_WATCH_STRICT_ID_SUFFIXES = arrayOf(
            "watch_while_time_bar_view",
            "watch_metadata_cards",
            "comments_entry_point",
            "watch_player"
        )
        private val YT_CHANNEL_ID_SUFFIXES = arrayOf(
            "channel_name",
            "owner_text",
            "author",
            "channel_title"
        )
        private val YT_TITLE_ID_SUFFIXES = arrayOf(
            "title",
            "video_title"
        )
        private val YT_MINIPLAYER_CLOSE_ID_SUFFIXES = arrayOf(
            "floaty_close_button",
            "miniplayer_close_button",
            "modern_miniplayer_close",
            "close_button"
        )
        private val IG_REELS_IDS = arrayOf(
            "com.instagram.android:id/clips_viewer_view_pager",
            "com.instagram.android:id/clips_viewer_root",
            "com.instagram.android:id/clips_video_container"
        )
        private val SNAP_SPOTLIGHT_IDS = arrayOf(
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        appStatePrefs = getSharedPreferences("still_app_state", Context.MODE_PRIVATE)
        ytStatsPrefs = getSharedPreferences("still_yt_stats", Context.MODE_PRIVATE)

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenInteractive = pm?.isInteractive ?: true

        fontSansReg = loadFont("fonts/lato_regular.ttf", Typeface.SANS_SERIF)
        fontSansSemi = loadFont("fonts/lato_semibold.ttf", Typeface.DEFAULT_BOLD)

        reloadRulesFromPrefs()

        if (!prefsRegistered) {
            appStatePrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
            ytStatsPrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
            prefsRegistered = true
        }
        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this, screenStateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        }
    }

    private fun isYouTubePackage(pkg: String): Boolean {
        if (pkg in YOUTUBE_PACKAGES) return true
        // Support custom YouTube clones while explicitly excluding YT Music, Studio, Kids, and TV
        if (pkg != packageName && pkg.endsWith(".youtube") &&
            !pkg.contains("music") && !pkg.contains("creator") &&
            !pkg.contains("kids") && !pkg.contains("tv")
        ) {
            return true
        }
        return false
    }

    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun loadFont(path: String, fallback: Typeface): Typeface {
        return try {
            Typeface.createFromAsset(assets, path)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun reloadRulesFromPrefs() {
        if (!::appStatePrefs.isInitialized || !::ytStatsPrefs.isInitialized) return
        val raw = appStatePrefs.getString("state_v1", "") ?: ""
        val shorts = HashMap<String, ShortRule>(4)
        val limitsByPkg = HashMap<String, LimitRule>(8)
        val nativeExtraWhitelist = ytStatsPrefs.getStringSet("native_whitelist", emptySet()) ?: emptySet()

        val wlNorm = HashSet<String>(nativeExtraWhitelist.size + 12)
        for (ch in nativeExtraWhitelist) {
            val n = YouTubeChannelClassifier.normalizeHandle(ch)
            if (n.isNotEmpty()) wlNorm.add(n)
        }

        var ytCfg = SmartYouTubeConfig(normalizedWhitelist = wlNorm)
        if (raw.isNotBlank()) {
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
                            limitsByPkg[pkg] = LimitRule(
                                packageName = pkg,
                                name = o.optString("name", pkg),
                                code = o.optString("code", "ST"),
                                limitMin = limitMin
                            )
                        }
                    }
                }
                val ytObj = root.optJSONObject("smartYouTube")
                val focusActive = root.optBoolean("sessionActive", false)
                if (ytObj != null) {
                    val wlArr = ytObj.optJSONArray("whitelist")
                    if (wlArr != null) {
                        for (i in 0 until wlArr.length()) {
                            val n = YouTubeChannelClassifier.normalizeHandle(wlArr.optString(i, ""))
                            if (n.isNotEmpty()) wlNorm.add(n)
                        }
                    }
                    val blNorm = HashSet<String>()
                    val blArr = ytObj.optJSONArray("blacklist")
                    if (blArr != null) {
                        for (i in 0 until blArr.length()) {
                            val n = YouTubeChannelClassifier.normalizeHandle(blArr.optString(i, ""))
                            if (n.isNotEmpty()) blNorm.add(n)
                        }
                    }
                    ytCfg = SmartYouTubeConfig(
                        enabled = ytObj.optBoolean("enabled", true),
                        quietStudyMode = ytObj.optBoolean("quietStudyMode", false),
                        gentleBannerOnly = ytObj.optBoolean("gentleBannerOnly", false),
                        allowProductivePastLimit = ytObj.optBoolean("allowProductivePastLimit", true),
                        normalizedWhitelist = wlNorm,
                        normalizedBlacklist = blNorm,
                        focusSessionActive = focusActive
                    )
                }
            } catch (_: Exception) {
            }
        }
        cachedRules = CachedRules(shorts = shorts, limitsByPkg = limitsByPkg, ytCfg = ytCfg)
        lastClassifiedKey = ""
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!screenInteractive || event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.android.systemui") return

        val eventType = event.eventType
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            currentForegroundPkg = pkg
        }

        // If user returned to Still itself, dismiss any YouTube overlay and flush stats
        if (pkg == packageName) {
            if (activeQuietOverlay != null || pendingYtRunnable != null || pendingProdSec > 0L || pendingUnprodSec > 0L) {
                cancelPendingYtIntervention()
                dismissQuietOverlay()
                flushBufferedYouTubeStats(force = true)
                lastYtKey = ""
                lastYtVerdict = ChannelVerdict.NEUTRAL
                lastYtTrackMs = 0L
            }
            return
        }

        val rules = cachedRules
        val isYt = isYouTubePackage(pkg)
        val isShortFormHost = isYt || pkg == PKG_INSTAGRAM || pkg == PKG_SNAPCHAT

        // FAST BATTERY EXIT: ignore content-change churn on all apps except YouTube/IG/Snap
        if (!isShortFormHost && eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return
        }

        val now = SystemClock.elapsedRealtime()

        // 1. Short-form blocker & Smart YouTube Guard
        var youtubeIsProductiveNow = false
        if (isShortFormHost) {
            val blockedShort = if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || now - lastShortCheckMs >= 400L) {
                lastShortCheckMs = now
                checkShortFormFeed(pkg, isYt, rules.shorts)
            } else {
                false
            }

            if (isYt && !blockedShort && rules.ytCfg.enabled) {
                // Skip re-inspection briefly while closing a blocked video to prevent overlay flicker
                if (now < closingVideoUntilMs) {
                    return
                }
                if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || now - lastYtInspectMs >= 450L) {
                    lastYtInspectMs = now
                    youtubeIsProductiveNow = inspectYouTubeChannel(pkg, rules.ytCfg)
                } else {
                    youtubeIsProductiveNow = lastYtVerdict == ChannelVerdict.PRODUCTIVE
                }
            }
        } else {
            // Left YouTube — cleanly dismiss any leftover overlay and reset YouTube state
            if (activeQuietOverlay != null || lastYtKey.isNotEmpty() || pendingYtRunnable != null ||
                lastYtVerdict != ChannelVerdict.NEUTRAL || pendingProdSec > 0L || pendingUnprodSec > 0L
            ) {
                cancelPendingYtIntervention()
                dismissQuietOverlay()
                flushBufferedYouTubeStats(force = true)
                lastYtKey = ""
                lastYtVerdict = ChannelVerdict.NEUTRAL
                lastYtTrackMs = 0L
            }
        }

        // 2. Daily App Limit check (O(1) map lookup + background thread + adaptive 45s/15s throttle)
        val matchingLimit = rules.limitsByPkg[pkg] ?: if (isYt) rules.limitsByPkg[PKG_YOUTUBE] else null
        if (matchingLimit != null) {
            val exemptEducationalYt = isYt &&
                rules.ytCfg.enabled &&
                rules.ytCfg.allowProductivePastLimit &&
                (youtubeIsProductiveNow || lastYtVerdict == ChannelVerdict.PRODUCTIVE)

            if (!exemptEducationalYt) {
                val lastUsed = lastKnownMinutesByPkg[pkg] ?: 0
                val approaching = matchingLimit.limitMin > 0 && lastUsed >= (matchingLimit.limitMin * 75) / 100
                val minIntervalMs = if (approaching) 15_000L else 45_000L
                val lastQuery = lastLimitQueryMsByPkg[pkg] ?: 0L

                if (now - lastQuery >= minIntervalMs) {
                    lastLimitQueryMsByPkg[pkg] = now
                    bgExecutor.execute {
                        enforceAppLimitAsync(matchingLimit, actualPkg = pkg)
                    }
                }
            }
        }
    }

    private fun hasAnyViewId(root: AccessibilityNodeInfo, ids: Array<String>): Boolean {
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

    private fun hasAnyViewIdSuffix(root: AccessibilityNodeInfo, pkg: String, suffixes: Array<String>): Boolean {
        for (suffix in suffixes) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId("$pkg:id/$suffix")
            } catch (_: Exception) {
                null
            }
            if (!nodes.isNullOrEmpty()) return true
        }
        return false
    }

    private fun extractFirstTextBySuffix(root: AccessibilityNodeInfo, pkg: String, suffixes: Array<String>): String {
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

    private fun collectBoundedNodeStrings(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        maxStrings: Int = 95
    ) {
        if (node == null || out.size >= maxStrings) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty()) {
            out.add(txt)
        }
        val desc = node.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty() && desc != txt && out.size < maxStrings) {
            out.add(desc)
        }
        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= maxStrings) break
            collectBoundedNodeStrings(node.getChild(i), out, maxStrings)
        }
    }

    private fun isWatchPageOpenStrict(root: AccessibilityNodeInfo, pkg: String): Boolean {
        return hasAnyViewIdSuffix(root, pkg, YT_WATCH_STRICT_ID_SUFFIXES)
    }

    private fun hasExpandedPlayer(root: AccessibilityNodeInfo, pkg: String): Boolean {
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
        return false
    }

    private fun isWatchPageFromStrings(candidates: List<String>): Boolean {
        var hasSubscribe = false
        var hasWatchAction = false
        var hasGoToChannel = false

        for (raw in candidates) {
            val lower = raw.lowercase()
            if (lower == "subscribe" || lower == "subscribed" || lower.startsWith("subscribe to ")) {
                hasSubscribe = true
            } else if (lower == "comments" || lower.startsWith("comments ") || lower == "share" || lower == "remix" || lower == "save" || lower == "download") {
                hasWatchAction = true
            } else if (lower.startsWith("go to channel")) {
                hasGoToChannel = true
            }
            if ((hasSubscribe && hasWatchAction) || (hasGoToChannel && hasWatchAction)) return true
        }
        return false
    }

    private fun extractYouTubeMetadata(
        initialChannel: String,
        initialTitle: String,
        candidates: List<String>
    ): Pair<String, String> {
        var channel = initialChannel
        var title = initialTitle

        if (channel.isNotBlank() && title.isNotBlank()) {
            return channel.trim() to title.trim()
        }

        if (channel.isBlank()) {
            for (s in candidates) {
                if (s.startsWith("Go to channel", ignoreCase = true)) {
                    channel = GO_TO_CHANNEL_PREFIX.replace(s, "").trim()
                    if (channel.isNotBlank()) break
                }
            }
        }

        if (channel.isBlank()) {
            for (s in candidates) {
                if (s.startsWith("Subscribe to ", ignoreCase = true)) {
                    channel = SUBSCRIBE_TO_PREFIX.replace(s, "").trimEnd('.').trim()
                    if (channel.isNotBlank()) break
                }
            }
        }

        if (channel.isBlank()) {
            for (s in candidates) {
                val m = HANDLE_REGEX.find(s)
                if (m != null) {
                    channel = m.value.trim()
                    break
                }
            }
        }

        if (title.isBlank()) {
            for (text in candidates) {
                if (text.length < 10 || text.startsWith("@") || CLOCK_REGEX.matches(text)) continue
                val lower = text.lowercase()
                if (lower in UI_CHROME_EXACT ||
                    lower.startsWith("go to channel") ||
                    lower.startsWith("subscribe to ") ||
                    lower.contains("likes") ||
                    lower.contains("views") ||
                    lower.contains("subscribers") ||
                    lower.contains("comments") ||
                    lower.startsWith("play ") ||
                    lower.startsWith("pause ") ||
                    lower.contains("double tap to") ||
                    lower.contains("seek ") ||
                    lower.contains("ago")
                ) {
                    continue
                }
                title = text
                break
            }
        }

        return channel.trim() to title.trim()
    }

    private fun inspectYouTubeChannel(pkg: String, cfg: SmartYouTubeConfig): Boolean {
        if (activeQuietOverlay != null) {
            return false
        }

        val root = rootInActiveWindow ?: return false
        val rootPkg = root.packageName?.toString()
        if (rootPkg != null && !isYouTubePackage(rootPkg)) {
            return false
        }

        val strictWatch = isWatchPageOpenStrict(root, pkg)
        var quickCh = ""
        var quickTitle = ""
        val candidates = ArrayList<String>(96)

        if (strictWatch) {
            quickCh = extractFirstTextBySuffix(root, pkg, YT_CHANNEL_ID_SUFFIXES)
            quickTitle = extractFirstTextBySuffix(root, pkg, YT_TITLE_ID_SUFFIXES)
            if (quickCh.isBlank() || quickTitle.isBlank()) {
                collectBoundedNodeStrings(root, candidates, maxStrings = 95)
            }
        } else {
            // Confirm via Litho strings so Home-feed inline autoplay previews never trigger false pauses
            collectBoundedNodeStrings(root, candidates, maxStrings = 95)
            val watchFromStrings = isWatchPageFromStrings(candidates)
            if (!watchFromStrings) {
                cancelPendingYtIntervention()
                flushBufferedYouTubeStats(force = false)
                lastYtKey = ""
                lastYtVerdict = ChannelVerdict.NEUTRAL
                lastYtTrackMs = 0L
                return false
            }
            quickCh = extractFirstTextBySuffix(root, pkg, YT_CHANNEL_ID_SUFFIXES)
            quickTitle = extractFirstTextBySuffix(root, pkg, YT_TITLE_ID_SUFFIXES)
        }

        val (channelName, videoTitle) = extractYouTubeMetadata(quickCh, quickTitle, candidates)
        if (channelName.isBlank() && videoTitle.isBlank()) {
            return lastYtVerdict == ChannelVerdict.PRODUCTIVE
        }

        val inspectionKey = "${channelName.lowercase()}|${videoTitle.take(32).lowercase()}"

        // Reuse cached classification when still on the same video (zero keyword scanning on playback ticks)
        val classification = if (inspectionKey == lastClassifiedKey) {
            lastClassification
        } else {
            val res = YouTubeChannelClassifier.classify(
                channelName = channelName,
                videoTitle = videoTitle,
                normalizedWhitelist = cfg.normalizedWhitelist,
                normalizedBlacklist = cfg.normalizedBlacklist
            )
            lastClassifiedKey = inspectionKey
            lastClassification = res
            res
        }
        lastYtVerdict = classification.verdict

        // Buffer watch-time stats in RAM; flush to disk at most every 30s
        val now = System.currentTimeMillis()
        pendingLastChannel = channelName.ifBlank { videoTitle.take(36) }
        pendingLastVerdict = classification.verdict.name
        if (lastYtTrackMs in 1 until now) {
            val deltaSec = ((now - lastYtTrackMs) / 1000L).coerceIn(0L, 15L)
            if (deltaSec > 0L) {
                when (classification.verdict) {
                    ChannelVerdict.PRODUCTIVE -> pendingProdSec += deltaSec
                    ChannelVerdict.UNPRODUCTIVE -> pendingUnprodSec += deltaSec
                    ChannelVerdict.NEUTRAL -> {}
                }
            }
        }
        lastYtTrackMs = now
        flushBufferedYouTubeStats(force = false)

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
                        pkg = pkg,
                        channelName = channelName,
                        videoTitle = videoTitle,
                        reason = classification.reason,
                        inspectionKey = inspectionKey,
                        gentleBannerOnly = cfg.gentleBannerOnly,
                        delayMs = if (cfg.quietStudyMode || cfg.focusSessionActive) 500L else 800L
                    )
                }
                return false
            }
            ChannelVerdict.NEUTRAL -> {
                if (cfg.quietStudyMode || cfg.focusSessionActive) {
                    if (inspectionKey != lastYtKey) {
                        lastYtKey = inspectionKey
                        scheduleQuietYouTubeIntervention(
                            pkg = pkg,
                            channelName = channelName,
                            videoTitle = videoTitle,
                            reason = "Quiet Study Mode only allows educational channels",
                            inspectionKey = inspectionKey,
                            gentleBannerOnly = cfg.gentleBannerOnly,
                            delayMs = 500L
                        )
                    }
                } else {
                    cancelPendingYtIntervention()
                }
                return false
            }
        }
    }

    private fun flushBufferedYouTubeStats(force: Boolean) {
        if (!::ytStatsPrefs.isInitialized) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastStatsFlushMs) < 30_000L) return
        if (pendingProdSec == 0L && pendingUnprodSec == 0L && pendingLastChannel.isEmpty()) return

        lastStatsFlushMs = now
        val day = todayKey()
        val editor = ytStatsPrefs.edit()
        if (pendingProdSec > 0L) {
            val k = "prod_sec_$day"
            editor.putLong(k, ytStatsPrefs.getLong(k, 0L) + pendingProdSec)
            pendingProdSec = 0L
        }
        if (pendingUnprodSec > 0L) {
            val k = "unprod_sec_$day"
            editor.putLong(k, ytStatsPrefs.getLong(k, 0L) + pendingUnprodSec)
            pendingUnprodSec = 0L
        }
        if (pendingLastChannel.isNotEmpty()) {
            editor.putString("last_channel", pendingLastChannel)
            editor.putString("last_verdict", pendingLastVerdict)
        }
        editor.apply()
    }

    private fun scheduleQuietYouTubeIntervention(
        pkg: String,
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
            if (!screenInteractive || !isYouTubePackage(currentForegroundPkg)) return@Runnable
            val label = channelName.ifBlank { videoTitle.take(36).ifBlank { "Unclassified YouTube Video" } }
            if (gentleBannerOnly) {
                showFloatingBanner(
                    "Quiet Focus Nudge",
                    "$label · $reason",
                    "#F59E0B"
                )
            } else {
                // Permanently pause playback (AUDIOFOCUS_GAIN prevents YouTube from auto-resuming!)
                pauseActiveMediaPlayback(hardStop = false)
                showQuietYouTubeOverlay(
                    pkg = pkg,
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

    // Uses permanent AUDIOFOCUS_GAIN (not TRANSIENT) so YouTube receives AUDIOFOCUS_LOSS and never auto-resumes!
    private fun pauseActiveMediaPlayback(hardStop: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val eventTime = SystemClock.uptimeMillis()

        try {
            am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            if (hardStop) {
                am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP, 0))
                am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_STOP, 0))
            }
        } catch (_: Exception) {
        }

        try {
            abandonHeldAudioFocus(am)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener {}
                .build()
            heldAudioFocusRequest = req
            am.requestAudioFocus(req)

            // Safe to abandon after 450ms because YouTube received permanent AUDIOFOCUS_LOSS and won't auto-resume
            mainHandler.postDelayed({ abandonHeldAudioFocus(am) }, 450L)
        } catch (_: Exception) {
        }
    }

    private fun abandonHeldAudioFocus(am: AudioManager) {
        val req = heldAudioFocusRequest ?: return
        heldAudioFocusRequest = null
        try {
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    private fun resumeMediaIfAllowed() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        abandonHeldAudioFocus(am)
        val eventTime = SystemClock.uptimeMillis()
        try {
            am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        } catch (_: Exception) {
        }
    }

    // Stops playback, exits watch page (and fullscreen if active), and closes the miniplayer cleanly without re-triggering
    private fun cancelAndCloseYouTubeVideo(pkg: String) {
        closingVideoUntilMs = SystemClock.elapsedRealtime() + 2200L
        lastYtKey = ""
        lastYtVerdict = ChannelVerdict.NEUTRAL
        cancelPendingYtIntervention()

        pauseActiveMediaPlayback(hardStop = true)
        performGlobalAction(GLOBAL_ACTION_BACK)

        mainHandler.postDelayed({
            pauseActiveMediaPlayback(hardStop = true)
            val root = rootInActiveWindow
            val stillInWatch = root != null && (isWatchPageOpenStrict(root, pkg) || hasExpandedPlayer(root, pkg))
            if (stillInWatch) {
                // First Back exited fullscreen; second Back collapses watch page to miniplayer
                performGlobalAction(GLOBAL_ACTION_BACK)
                mainHandler.postDelayed({
                    pauseActiveMediaPlayback(hardStop = true)
                    tryClickMiniplayerClose(pkg)
                }, 280L)
            } else {
                val closedMini = tryClickMiniplayerClose(pkg)
                if (!closedMini) {
                    // Retry once more in case miniplayer animation was still finishing
                    mainHandler.postDelayed({
                        pauseActiveMediaPlayback(hardStop = true)
                        tryClickMiniplayerClose(pkg)
                    }, 320L)
                }
            }
        }, 280L)
    }

    private fun tryClickMiniplayerClose(pkg: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val rootPkg = root.packageName?.toString()
        if (rootPkg != null && !isYouTubePackage(rootPkg)) return false

        // 1. Try known miniplayer close resource IDs
        for (suffix in YT_MINIPLAYER_CLOSE_ID_SUFFIXES) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId("$pkg:id/$suffix")
            } catch (_: Exception) {
                null
            }
            if (!nodes.isNullOrEmpty()) {
                for (n in nodes) {
                    if (clickNodeOrParent(n)) return true
                }
            }
        }

        // 2. Litho fallback: find a Close/Dismiss button in the lower half of the screen (where miniplayer sits)
        val minY = (resources.displayMetrics.heightPixels * 0.55f).toInt()
        return findAndClickLowerCloseNode(root, minY = minY, depth = 0)
    }

    private fun findAndClickLowerCloseNode(node: AccessibilityNodeInfo?, minY: Int, depth: Int): Boolean {
        if (node == null || depth > 14) return false
        val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val isCloseDesc = desc == "close" ||
            desc == "close player" ||
            desc == "close miniplayer" ||
            desc == "dismiss" ||
            desc == "dismiss miniplayer" ||
            (desc.contains("close") && desc.contains("player")) ||
            txt == "close"

        if (isCloseDesc) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top >= minY && clickNodeOrParent(node)) {
                return true
            }
        }
        val count = node.childCount
        for (i in 0 until count) {
            if (findAndClickLowerCloseNode(node.getChild(i), minY = minY, depth = depth + 1)) return true
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var curr: AccessibilityNodeInfo? = node
        var hops = 0
        while (curr != null && hops < 4) {
            if (curr.isClickable) {
                if (curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            curr = curr.parent
            hops++
        }
        return false
    }

    private fun saveChannelToWhitelist(channelName: String) {
        if (!::appStatePrefs.isInitialized || !::ytStatsPrefs.isInitialized) return
        val clean = channelName.trim()
        if (clean.isEmpty()) return

        val existing = HashSet(ytStatsPrefs.getStringSet("native_whitelist", emptySet()) ?: emptySet())
        existing.add(clean)
        ytStatsPrefs.edit().putStringSet("native_whitelist", existing).apply()

        val raw = appStatePrefs.getString("state_v1", "") ?: ""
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
                    appStatePrefs.edit().putString("state_v1", root.toString()).apply()
                }
            } catch (_: Exception) {
            }
        }
        reloadRulesFromPrefs()
    }

    private fun showQuietYouTubeOverlay(
        pkg: String,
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

            val rootLayout = object : LinearLayout(this) {
                override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
                    if (event?.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                        removeQuietOverlaySafe(wm)
                        cancelAndCloseYouTubeVideo(pkg)
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(oledBlack)
                setPadding(dp(24), dp(24), dp(24), dp(24))
                isFocusableInTouchMode = true
                requestFocus()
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
                typeface = fontSansSemi
                setTextColor(emerald)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                letterSpacing = 0.16f
            }

            val titleTv = TextView(this).apply {
                text = displayTitle
                typeface = fontSansSemi
                setTextColor(primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setPadding(0, dp(8), 0, dp(6))
            }

            val copyTv = TextView(this).apply {
                text = "$reason. Stay focused, or mark this channel as educational if you're using it to study."
                typeface = fontSansReg
                setTextColor(muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, 0, 0, dp(18))
            }

            val backBtn = TextView(this).apply {
                text = "Back to Study"
                typeface = fontSansSemi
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
                    cancelAndCloseYouTubeVideo(pkg)
                }
            }

            val markBtn = TextView(this).apply {
                text = if (channelName.isNotBlank()) "Mark \"$channelName\" as Productive" else "Allow as Educational"
                typeface = fontSansSemi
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
                    resumeMediaIfAllowed()
                    showFloatingBanner("Marked Productive", "$displayTitle added to study channels", "#34D399")
                }
            }

            val snoozeBtn = TextView(this).apply {
                text = "Allow 5 minutes"
                typeface = fontSansReg
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#71717A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), dp(12), dp(12), dp(4))
                setOnClickListener {
                    snoozedKeysUntilMs[inspectionKey] = System.currentTimeMillis() + 5 * 60_000L
                    removeQuietOverlaySafe(wm)
                    resumeMediaIfAllowed()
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
        if (activeQuietOverlay == null) return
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
        pauseActiveMediaPlayback(hardStop = false)
        performGlobalAction(GLOBAL_ACTION_BACK)

        val feedLabel = when {
            isYt -> "YouTube Shorts"
            pkg == PKG_INSTAGRAM -> "Instagram Reels"
            else -> "Snapchat Spotlight"
        }
        showFloatingBanner("$feedLabel Blocked", "Returned to main feed · Stay present", "#34D399")
        return true
    }

    private fun enforceAppLimitAsync(rule: LimitRule, actualPkg: String) {
        val usedMin = try {
            UsageStatsHelper.getTodayAppMinutes(this, actualPkg)
        } catch (_: Exception) {
            return
        }
        lastKnownMinutesByPkg[actualPkg] = usedMin

        if (usedMin >= rule.limitMin) {
            mainHandler.post {
                // Only launch lock screen if the limited app is STILL in the foreground
                if (!screenInteractive || currentForegroundPkg != actualPkg) return@post
                val now = SystemClock.elapsedRealtime()
                if (now - lastLockLaunchMs < 2500L) return@post
                lastLockLaunchMs = now

                val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("app_name", rule.name)
                    putExtra("app_code", rule.code)
                    putExtra("used_min", usedMin)
                    putExtra("limit_min", rule.limitMin)
                }
                startActivity(lockIntent)
            }
            return
        }

        val pct = (usedMin * 100) / rule.limitMin
        val today = todayKey()
        if (pct >= 80 && warnedDateByPkg[actualPkg] != today) {
            if (currentForegroundPkg != actualPkg) return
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
                typeface = fontSansSemi
            }
            val descTv = TextView(this).apply {
                text = desc
                setTextColor(Color.parseColor("#A1A1AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = fontSansReg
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
        flushBufferedYouTubeStats(force = true)
        dismissQuietOverlay()
    }

    override fun onDestroy() {
        cancelPendingYtIntervention()
        flushBufferedYouTubeStats(force = true)
        if (prefsRegistered) {
            try {
                appStatePrefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
                ytStatsPrefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
            } catch (_: Exception) {
            }
            prefsRegistered = false
        }
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenStateReceiver)
            } catch (_: Exception) {
            }
            screenReceiverRegistered = false
        }
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) abandonHeldAudioFocus(am)
        bgExecutor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            removeBannerSafe(wm)
            removeQuietOverlaySafe(wm)
        }
        super.onDestroy()
    }
}
