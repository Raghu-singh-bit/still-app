package com.still.wellbeing

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object UsageStatsHelper {

    private val PRODUCTIVE_KEYWORDS = listOf(
        "notion", "kindle", "github", "docs", "sheets", "slides", "drive",
        "classroom", "khan", "anki", "obsidian", "todoist", "ticktick",
        "calendar", "duolingo", "coursera", "udemy", "physicswallah", "unacademy",
        "allen", "forest", "replit", "termux", "vscode", "code", "pdf",
        "reader", "wps", "office", "onenote", "evernote", "keep", "notes",
        "calculator", "desmos", "wolfram", "chatgpt", "openai", "gemini",
        "claude", "perplexity", "notebooklm", "sololearn", "leetcode", "stack"
    )

    private val UNPRODUCTIVE_KEYWORDS = listOf(
        "instagram", "youtube", "reddit", "twitter", "tiktok", "musically",
        "snapchat", "facebook", "netflix", "primevideo", "hotstar", "disney",
        "twitch", "pinterest", "threads", "pubg", "bgmi", "krafton", "supercell",
        "clash", "plarium", "mech", "freefire", "garena", "roblox", "minecraft",
        "activision", "gameloft", "game", "jiocinema", "zee5", "sonyliv", "mxplayer"
    )

    @Suppress("DEPRECATION")
    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun getTodayDateLabel(): String {
        val fmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        return fmt.format(Date())
    }

    private fun getHomeLauncherPackages(pm: PackageManager): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        return try {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun isUserVisibleApp(pm: PackageManager, pkg: String, ignored: Set<String>): Boolean {
        if (pkg in ignored) return false
        if (pkg == "com.android.systemui" || pkg == "android") return false
        return try {
            pm.getLaunchIntentForPackage(pkg) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun getAppDisplayName(pm: PackageManager, pkg: String): String {
        return try {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().trim().ifEmpty { pkg }
        } catch (_: Exception) {
            pkg.substringAfterLast('.')
        }
    }

    private fun makeAppCode(name: String): String {
        val clean = name.replace(Regex("[^A-Za-z0-9 ]"), "").trim()
        val parts = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> "${parts[0][0]}${parts[1][0]}".uppercase(Locale.US)
            clean.length >= 2 -> clean.substring(0, 2).uppercase(Locale.US)
            clean.isNotEmpty() -> clean.uppercase(Locale.US)
            else -> "AP"
        }
    }

    private fun defaultCategory(pkg: String, name: String): String {
        val combined = "${pkg.lowercase(Locale.US)} ${name.lowercase(Locale.US)}"
        if (PRODUCTIVE_KEYWORDS.any { combined.contains(it) }) return "P"
        if (UNPRODUCTIVE_KEYWORDS.any { combined.contains(it) }) return "U"
        return "N"
    }

    @Suppress("DEPRECATION")
    private fun queryForegroundMsByEvents(
        usm: UsageStatsManager,
        startTime: Long,
        endTime: Long,
        pm: PackageManager,
        ignored: Set<String>
    ): Map<String, Long> {
        val totals = mutableMapOf<String, Long>()
        val activeStart = mutableMapOf<String, Long>()
        val maxSingleSessionMs = 4L * 60L * 60L * 1000L

        val events = usm.queryEvents(startTime, endTime) ?: return totals
        val event = UsageEvents.Event()

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            if (!isUserVisibleApp(pm, pkg, ignored)) continue

            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    activeStart[pkg] = event.timeStamp
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    val started = activeStart.remove(pkg)
                    if (started != null && event.timeStamp >= started) {
                        val delta = (event.timeStamp - started).coerceAtMost(maxSingleSessionMs)
                        totals[pkg] = (totals[pkg] ?: 0L) + delta
                    }
                }
            }
        }

        for ((pkg, started) in activeStart) {
            if (endTime > started) {
                val delta = (endTime - started).coerceAtMost(maxSingleSessionMs)
                totals[pkg] = (totals[pkg] ?: 0L) + delta
            }
        }

        return totals
    }

    private fun summarizeCategories(
        usageMs: Map<String, Long>,
        pm: PackageManager,
        categoryOverrides: Map<String, String>
    ): Triple<Int, Int, Int> {
        var prod = 0L
        var neut = 0L
        var unprod = 0L

        for ((pkg, ms) in usageMs) {
            val mins = (ms / 60000.0).roundToInt()
            if (mins <= 0) continue
            val name = getAppDisplayName(pm, pkg)
            val cat = categoryOverrides[pkg] ?: defaultCategory(pkg, name)
            when (cat) {
                "P" -> prod += mins
                "U" -> unprod += mins
                else -> neut += mins
            }
        }
        return Triple(prod.toInt(), neut.toInt(), unprod.toInt())
    }

    fun getRealUsagePayloadJson(context: Context, savedCategoriesJson: String): String {
        val result = JSONObject()
        val hasPerm = hasUsageStatsPermission(context)
        result.put("hasPermission", hasPerm)
        result.put("dateLabel", getTodayDateLabel())

        val pm = context.packageManager
        val ignored = getHomeLauncherPackages(pm) + context.packageName

        val categoryOverrides = mutableMapOf<String, String>()
        try {
            if (savedCategoriesJson.isNotBlank()) {
                val obj = JSONObject(savedCategoriesJson)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = obj.optString(key, "")
                    if (value == "P" || value == "N" || value == "U") {
                        categoryOverrides[key] = value
                    }
                }
            }
        } catch (_: Exception) {
        }

        val installedList = mutableListOf<Triple<String, String, String>>()
        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
            val seen = mutableSetOf<String>()
            for (ri in resolveInfos) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg in ignored || !seen.add(pkg)) continue
                val name = ri.loadLabel(pm).toString().trim().ifEmpty { pkg }
                installedList.add(Triple(pkg, name, makeAppCode(name)))
            }
            installedList.sortBy { it.second.lowercase(Locale.US) }
        } catch (_: Exception) {
        }

        val installedArray = JSONArray()
        for ((pkg, name, code) in installedList) {
            installedArray.put(JSONObject().apply {
                put("packageName", pkg)
                put("name", name)
                put("code", code)
            })
        }
        result.put("installedApps", installedArray)

        if (!hasPerm) {
            return result.toString()
        }

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        if (usm == null) {
            result.put("hasPermission", false)
            return result.toString()
        }

        val now = System.currentTimeMillis()
        val startOfTodayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfToday = startOfTodayCal.timeInMillis

        val todayUsageMs = queryForegroundMsByEvents(usm, startOfToday, now, pm, ignored)
        val todayApps = JSONArray()
        todayUsageMs.entries
            .map { (pkg, ms) -> Pair(pkg, (ms / 60000.0).roundToInt()) }
            .filter { it.second >= 1 }
            .sortedByDescending { it.second }
            .forEach { (pkg, mins) ->
                val name = getAppDisplayName(pm, pkg)
                val cat = categoryOverrides[pkg] ?: defaultCategory(pkg, name)
                todayApps.put(JSONObject().apply {
                    put("id", pkg)
                    put("packageName", pkg)
                    put("name", name)
                    put("code", makeAppCode(name))
                    put("minutesToday", mins)
                    put("category", cat)
                })
            }
        result.put("todayApps", todayApps)

        val charts = JSONObject()

        val todayLabels = JSONArray(listOf("6a", "12p", "4p", "8p", "Now"))
        val todayBuckets = JSONArray()
        val hourBounds = listOf(0 to 6, 6 to 12, 12 to 16, 16 to 20, 20 to 24)
        for ((hStart, hEnd) in hourBounds) {
            val bStart = (startOfTodayCal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, hStart)
            }.timeInMillis
            val bEnd = (startOfTodayCal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, hEnd)
            }.timeInMillis.coerceAtMost(now)

            if (bStart < now && bEnd > bStart) {
                val map = queryForegroundMsByEvents(usm, bStart, bEnd, pm, ignored)
                val (p, n, u) = summarizeCategories(map, pm, categoryOverrides)
                todayBuckets.put(JSONObject().apply {
                    put("p", p)
                    put("n", n)
                    put("u", u)
                })
            } else {
                todayBuckets.put(JSONObject().apply {
                    put("p", 0); put("n", 0); put("u", 0)
                })
            }
        }
        charts.put("today", JSONObject().apply {
            put("labels", todayLabels)
            put("data", todayBuckets)
        })

        val dayFmt = SimpleDateFormat("EEE", Locale.getDefault())
        val d7Labels = JSONArray()
        val d7Data = JSONArray()
        for (daysAgo in 6 downTo 0) {
            val dayStartCal = (startOfTodayCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, -daysAgo)
            }
            val dayStart = dayStartCal.timeInMillis
            val dayEnd = if (daysAgo == 0) {
                now
            } else {
                (dayStartCal.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_YEAR, 1)
                }.timeInMillis
            }
            d7Labels.put(dayFmt.format(Date(dayStart)))
            val dayMap = if (daysAgo == 0) {
                todayUsageMs
            } else {
                queryForegroundMsByEvents(usm, dayStart, dayEnd, pm, ignored)
            }
            val (p, n, u) = summarizeCategories(dayMap, pm, categoryOverrides)
            d7Data.put(JSONObject().apply {
                put("p", p)
                put("n", n)
                put("u", u)
            })
        }
        charts.put("7d", JSONObject().apply {
            put("labels", d7Labels)
            put("data", d7Data)
        })

        val d30Labels = JSONArray(listOf("W1", "W2", "W3", "W4"))
        val d30Data = JSONArray()
        for (weekIdx in 3 downTo 0) {
            val wEndCal = (startOfTodayCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, -(weekIdx * 7) + 1)
            }
            val wStartCal = (wEndCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, -7)
            }
            val wStart = wStartCal.timeInMillis
            val wEnd = wEndCal.timeInMillis.coerceAtMost(now)
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, wStart, wEnd)
            val agg = mutableMapOf<String, Long>()
            stats?.forEach { st ->
                val pkg = st.packageName ?: return@forEach
                if (st.totalTimeInForeground > 0 && isUserVisibleApp(pm, pkg, ignored)) {
                    agg[pkg] = (agg[pkg] ?: 0L) + st.totalTimeInForeground
                }
            }
            val (p, n, u) = summarizeCategories(agg, pm, categoryOverrides)
            d30Data.put(JSONObject().apply {
                put("p", p)
                put("n", n)
                put("u", u)
            })
        }
        charts.put("30d", JSONObject().apply {
            put("labels", d30Labels)
            put("data", d30Data)
        })

        result.put("charts", charts)
        return result.toString()
    }
}
