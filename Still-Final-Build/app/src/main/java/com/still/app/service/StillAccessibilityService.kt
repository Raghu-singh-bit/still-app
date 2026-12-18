package com.still.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.still.app.data.StillPrefs
import com.still.app.overlay.QuietOverlayManager
import com.still.app.youtube.ChannelVerdict
import com.still.app.youtube.YouTubeClassifier

class StillAccessibilityService : AccessibilityService() {

    private lateinit var prefs: StillPrefs
    private lateinit var overlayManager: QuietOverlayManager
    private val handler = Handler(Looper.getMainLooper())
    private var pendingIntervention: Runnable? = null
    private var lastInspectedKey: String = ""
    private var lastTrackTimestamp: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = StillPrefs(this)
        overlayManager = QuietOverlayManager(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val pkg = event?.packageName?.toString() ?: root.packageName?.toString() ?: return

        when (pkg) {
            "com.google.android.youtube" -> handleYouTube(root)
            "com.instagram.android" -> if (prefs.blockShortsReels) blockInstagramReels(root)
            "com.snapchat.android" -> if (prefs.blockShortsReels) blockSnapchatSpotlight(root)
            else -> cancelPendingIntervention()
        }
    }

    private fun handleYouTube(root: AccessibilityNodeInfo) {
        if (prefs.blockShortsReels && isYouTubeShortsVisible(root)) {
            cancelPendingIntervention()
            performGlobalAction(GLOBAL_ACTION_BACK)
            return
        }

        if (!prefs.smartYouTubeEnabled) return

        val channelName = extractFirstText(
            root,
            listOf(
                "com.google.android.youtube:id/channel_name",
                "com.google.android.youtube:id/owner_text",
                "com.google.android.youtube:id/author"
            )
        )
        val videoTitle = extractFirstText(
            root,
            listOf(
                "com.google.android.youtube:id/title",
                "com.google.android.youtube:id/video_title"
            )
        )

        if (channelName.isBlank() && videoTitle.isBlank()) return

        val classifier = YouTubeClassifier(
            whitelist = prefs.getWhitelistedChannels(),
            blacklist = prefs.getBlacklistedChannels()
        )
        val result = classifier.classify(channelName, videoTitle)

        // Track watch time delta (capped at 15s per event tick)
        val now = System.currentTimeMillis()
        if (lastTrackTimestamp > 0L) {
            val deltaSec = ((now - lastTrackTimestamp) / 1000L).coerceIn(0L, 15L)
            if (deltaSec > 0L) {
                prefs.addYouTubeTime(
                    isProductive = result.verdict == ChannelVerdict.PRODUCTIVE,
                    seconds = deltaSec
                )
            }
        }
        lastTrackTimestamp = now

        val inspectionKey = "$channelName|$videoTitle"
        when (result.verdict) {
            ChannelVerdict.PRODUCTIVE -> {
                cancelPendingIntervention()
                overlayManager.dismiss()
            }
            ChannelVerdict.UNPRODUCTIVE -> {
                if (inspectionKey != lastInspectedKey) {
                    lastInspectedKey = inspectionKey
                    scheduleQuietIntervention(channelName, result.reason)
                }
            }
            ChannelVerdict.NEUTRAL -> {
                if ((prefs.quietStudyMode || prefs.focusSessionActive) && inspectionKey != lastInspectedKey) {
                    lastInspectedKey = inspectionKey
                    scheduleQuietIntervention(channelName, "Quiet Study Mode only allows educational channels")
                } else {
                    cancelPendingIntervention()
                }
            }
        }
    }

    private fun scheduleQuietIntervention(channelName: String, reason: String) {
        cancelPendingIntervention()
        val runnable = Runnable {
            overlayManager.showQuietYouTubePrompt(
                channelName = channelName,
                reason = reason,
                onBackToStudy = {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    performGlobalAction(GLOBAL_ACTION_HOME)
                },
                onMarkProductive = {
                    if (channelName.isNotBlank()) {
                        prefs.addWhitelistedChannel(channelName)
                    }
                    lastInspectedKey = ""
                }
            )
        }
        pendingIntervention = runnable
        // 3-second quiet grace delay so accidental taps aren't interrupted
        handler.postDelayed(runnable, 3000L)
    }

    private fun cancelPendingIntervention() {
        pendingIntervention?.let { handler.removeCallbacks(it) }
        pendingIntervention = null
    }

    private fun isYouTubeShortsVisible(root: AccessibilityNodeInfo): Boolean {
        val shortsIds = listOf(
            "com.google.android.youtube:id/reel_recycler",
            "com.google.android.youtube:id/reel_player_page_container",
            "com.google.android.youtube:id/reel_watch_fragment_root"
        )
        return shortsIds.any { id ->
            root.findAccessibilityNodeInfosByViewId(id).isNotEmpty()
        }
    }

    private fun blockInstagramReels(root: AccessibilityNodeInfo) {
        val reelsNodes = root.findAccessibilityNodeInfosByViewId(
            "com.instagram.android:id/clips_viewer_view_pager"
        )
        if (reelsNodes.isNotEmpty()) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun blockSnapchatSpotlight(root: AccessibilityNodeInfo) {
        val spotlightNodes = root.findAccessibilityNodeInfosByText("Spotlight")
        if (spotlightNodes.any { it.isSelected }) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun extractFirstText(root: AccessibilityNodeInfo, ids: List<String>): String {
        for (id in ids) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            val text = nodes.firstOrNull()?.text?.toString()?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return ""
    }

    override fun onInterrupt() {
        cancelPendingIntervention()
        overlayManager.dismiss()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPendingIntervention()
        overlayManager.dismiss()
    }
}
