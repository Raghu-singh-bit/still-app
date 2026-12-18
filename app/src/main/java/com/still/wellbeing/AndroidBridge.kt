package com.still.wellbeing

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class AndroidBridge(
    private val activity: AppCompatActivity,
    private val webView: WebView
) {

    private val prefs = activity.getSharedPreferences("still_app_state", Context.MODE_PRIVATE)
    private val ytPrefs = activity.getSharedPreferences("still_yt_stats", Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()

    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(activity, StillAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            activity.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentStr = splitter.next()
            val comp = ComponentName.unflattenFromString(componentStr)
            if (comp != null && comp == expected) {
                return true
            }
        }
        return false
    }

    @JavascriptInterface
    fun isAndroidApp(): Boolean = true

    @JavascriptInterface
    fun getAppVersion(): String = "1.2"

    @JavascriptInterface
    fun hasUsagePermission(): Boolean = UsageStatsHelper.hasUsageStatsPermission(activity)

    @JavascriptInterface
    fun getTodayDateLabel(): String = UsageStatsHelper.getTodayDateLabel()

    @JavascriptInterface
    fun getPermissionStatesJson(): String {
        val usageGranted = UsageStatsHelper.hasUsageStatsPermission(activity)
        val overlayGranted = Settings.canDrawOverlays(activity)
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(activity.packageName) == true
        val a11yGranted = isAccessibilityEnabled()

        return JSONObject().apply {
            put("usage", usageGranted)
            put("overlay", overlayGranted)
            put("battery", batteryUnrestricted)
            put("a11y", a11yGranted)
        }.toString()
    }

    @JavascriptInterface
    fun getYouTubeStatsJson(): String {
        val day = todayKey()
        val prodSec = ytPrefs.getLong("prod_sec_$day", 0L)
        val unprodSec = ytPrefs.getLong("unprod_sec_$day", 0L)
        val lastChannel = ytPrefs.getString("last_channel", "") ?: ""
        val lastVerdict = ytPrefs.getString("last_verdict", "") ?: ""

        val nativeWhitelist = JSONArray()
        val extraSet = ytPrefs.getStringSet("native_whitelist", emptySet()) ?: emptySet()
        for (ch in extraSet) {
            if (ch.isNotBlank()) nativeWhitelist.put(ch)
        }

        return JSONObject().apply {
            put("productiveMin", (prodSec / 60L).toInt())
            put("unproductiveMin", (unprodSec / 60L).toInt())
            put("lastChannel", lastChannel)
            put("lastVerdict", lastVerdict)
            put("nativeWhitelist", nativeWhitelist)
        }.toString()
    }

    @JavascriptInterface
    fun openPermissionSettings(permId: String) {
        activity.runOnUiThread {
            val intent = when (permId) {
                "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                "overlay" -> Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${activity.packageName}")
                )
                "a11y" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                "battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                else -> Intent(Settings.ACTION_SETTINGS)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                activity.startActivity(intent)
            } catch (_: Exception) {
                try {
                    activity.startActivity(
                        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Exception) {
                }
            }
        }
    }

    @JavascriptInterface
    fun requestRealUsageDataAsync(savedCategoriesJson: String) {
        executor.execute {
            val json = try {
                UsageStatsHelper.getRealUsagePayloadJson(activity, savedCategoriesJson)
            } catch (e: Exception) {
                JSONObject().apply {
                    put("hasPermission", false)
                    put("error", e.message ?: "Unknown error")
                }.toString()
            }
            val quoted = JSONObject.quote(json)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    webView.evaluateJavascript(
                        "if (window.onAndroidUsageData) { window.onAndroidUsageData($quoted); }",
                        null
                    )
                }
            }
        }
    }

    @JavascriptInterface
    fun getRealUsageDataJson(savedCategoriesJson: String): String {
        return try {
            UsageStatsHelper.getRealUsagePayloadJson(activity, savedCategoriesJson)
        } catch (e: Exception) {
            JSONObject().apply {
                put("hasPermission", false)
                put("error", e.message ?: "Unknown error")
            }.toString()
        }
    }

    @JavascriptInterface
    fun saveAppState(json: String) {
        prefs.edit().putString("state_v1", json).apply()
    }

    @JavascriptInterface
    fun loadAppState(): String {
        return prefs.getString("state_v1", "") ?: ""
    }

    fun shutdown() {
        executor.shutdownNow()
    }
}
