package com.still.app.data

import android.content.Context
import android.content.SharedPreferences

class StillPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("still_final_prefs", Context.MODE_PRIVATE)

    var blockShortsReels: Boolean
        get() = prefs.getBoolean("block_shorts_reels", true)
        set(value) = prefs.edit().putBoolean("block_shorts_reels", value).apply()

    var smartYouTubeEnabled: Boolean
        get() = prefs.getBoolean("smart_youtube_enabled", true)
        set(value) = prefs.edit().putBoolean("smart_youtube_enabled", value).apply()

    var quietStudyMode: Boolean
        get() = prefs.getBoolean("quiet_study_mode", false)
        set(value) = prefs.edit().putBoolean("quiet_study_mode", value).apply()

    var focusSessionActive: Boolean
        get() = prefs.getBoolean("focus_session_active", false)
        set(value) = prefs.edit().putBoolean("focus_session_active", value).apply()

    var productiveYouTubeSeconds: Long
        get() = prefs.getLong("yt_productive_sec", 0L)
        set(value) = prefs.edit().putLong("yt_productive_sec", value).apply()

    var unproductiveYouTubeSeconds: Long
        get() = prefs.getLong("yt_unproductive_sec", 0L)
        set(value) = prefs.edit().putLong("yt_unproductive_sec", value).apply()

    fun getWhitelistedChannels(): Set<String> {
        return prefs.getStringSet(
            "yt_whitelist",
            setOf(
                "Physics Wallah",
                "Mohit Tyagi",
                "Neha Agrawal",
                "Khan Academy",
                "3Blue1Brown",
                "Apna College",
                "CodeWithHarry",
                "NCERT Official"
            )
        )?.toSet() ?: emptySet()
    }

    fun addWhitelistedChannel(channel: String) {
        val clean = channel.trim()
        if (clean.isEmpty()) return
        val updated = getWhitelistedChannels().toMutableSet().apply { add(clean) }
        prefs.edit().putStringSet("yt_whitelist", updated).apply()
        removeBlacklistedChannel(clean)
    }

    fun removeWhitelistedChannel(channel: String) {
        val updated = getWhitelistedChannels().toMutableSet().apply { remove(channel) }
        prefs.edit().putStringSet("yt_whitelist", updated).apply()
    }

    fun getBlacklistedChannels(): Set<String> {
        return prefs.getStringSet("yt_blacklist", emptySet())?.toSet() ?: emptySet()
    }

    fun addBlacklistedChannel(channel: String) {
        val clean = channel.trim()
        if (clean.isEmpty()) return
        val updated = getBlacklistedChannels().toMutableSet().apply { add(clean) }
        prefs.edit().putStringSet("yt_blacklist", updated).apply()
        removeWhitelistedChannel(clean)
    }

    fun removeBlacklistedChannel(channel: String) {
        val updated = getBlacklistedChannels().toMutableSet().apply { remove(channel) }
        prefs.edit().putStringSet("yt_blacklist", updated).apply()
    }

    fun addYouTubeTime(isProductive: Boolean, seconds: Long) {
        if (seconds <= 0) return
        if (isProductive) {
            productiveYouTubeSeconds += seconds
        } else {
            unproductiveYouTubeSeconds += seconds
        }
    }
}
