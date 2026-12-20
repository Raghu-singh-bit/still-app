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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object UsageStatsHelper {

    private data class AppMeta(
        val packageName: String,
        val name: String,
        val code: String,
        val defaultCategory: String
    )

    private const val CACHE_TTL_MS = 5L * 60L * 1000L
    private const val MAX_SINGLE_SESSION_MS = 4L * 60L * 60L * 1000L
    private const val ONE_WEEK_MS = 7L * 24L * 60L * 60L * 1000L

    @Volatile
    private var cachedAppMap: Map<String, AppMeta> = emptyMap()

    @Volatile
    private var cachedSortedApps: List<AppMeta> = emptyList()

    @Volatile
    private var cacheTimestampMs: Long = 0L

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

    @Synchronized
    private fun getInstalledAppCache(context: Context): Pair<Map<String, AppMeta>, List<AppMeta>> {
        val now = System.currentTimeMillis()
        if (cachedAppMap.isNotEmpty() && (now - cacheTimestampMs) < CACHE_TTL_MS) {
            return cachedAppMap to cachedSortedApps
        }

        val pm = context.packageManager
        val ignored = getHomeLauncherPackages(pm) + context.packageName + "com.android.systemui" + "android"
        val map = HashMap<String, AppMeta>(128)

        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
            for (ri in resolveInfos) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg in ignored || map.containsKey(pkg)) continue
                val name = ri.loadLabel(pm).toString().trim().ifEmpty { pkg.substringAfterLast('.') }
                map[pkg] = AppMeta(
                    packageName = pkg,
                    name = name,
                    code = makeAppCode(name),
                    defaultCategory = defaultCategory(pkg, name)
                )
            }
        } catch (_: Exception) {
        }

        val sorted = map.values.sortedBy { it.name.lowercase(Locale.US) }
        cachedAppMap = map
        cachedSortedApps = sorted
        cacheTimestampMs = now
        return map to sorted
    }

    private fun overlapMs(startA: Long, endA: Long, startB: Long, endB: Long): Long {
        val s = max(startA, startB)
        val e = min(endA, endB)
        return if (e > s) e - s else 0L
    }

    @Suppress("DEPRECATION")
    fun getRealUsagePayloadJson(context: Context, savedCategoriesJson: String): String {
        val result = JSONObject()
        val hasPerm = hasUsageStatsPermission(context)
        result.put("hasPermission", hasPerm)
        result.put("dateLabel", getTodayDateLabel())

        val (appMap, sortedApps) = getInstalledAppCache(context)

        val installedArray = JSONArray()
        for (meta in sortedApps) {
            installedArray.put(JSONObject().apply {
                put("packageName", meta.packageName)
                put("name", meta.name)
                put("code", meta.code)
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

        val categoryOverrides = HashMap<String, String>()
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

        fun categoryOf(meta: AppMeta): String = categoryOverrides[meta.packageName] ?: meta.defaultCategory

        val now = System.currentTimeMillis()
        val startOfTodayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfToday = startOfTodayCal.timeInMillis

        // Precompute 7-day boundaries (index 0 = 6 days ago ... index 6 = today)
        val dayStarts = LongArray(7)
        val dayEnds = LongArray(7)
        val d7Labels = JSONArray()
        val dayFmt = SimpleDateFormat("EEE", Locale.getDefault())
        for (idx in 0..6) {
            val daysAgo = 6 - idx
            val cal = (startOfTodayCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, -daysAgo)
            }
            dayStarts[idx] = cal.timeInMillis
            dayEnds[idx] = if (daysAgo == 0) {
                now
            } else {
                (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
            }
            d7Labels.put(dayFmt.format(Date(dayStarts[idx])))
        }

        // Precompute Today's 5 hourly bucket boundaries: 0-6, 6-12, 12-16, 16-20, 20-24
        val hourBounds = intArrayOf(0, 6, 12, 16, 20, 24)
        val bucketStarts = LongArray(5)
        val bucketEnds = LongArray(5)
        for (b in 0..4) {
            bucketStarts[b] = (startOfTodayCal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, hourBounds[b])
            }.timeInMillis
            bucketEnds[b] = (startOfTodayCal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, hourBounds[b + 1])
            }.timeInMillis.coerceAtMost(now)
        }

        val todayAppMs = HashMap<String, Long>(64)
        val bucketP = LongArray(5)
        val bucketN = LongArray(5)
        val bucketU = LongArray(5)
        val dayP = LongArray(7)
        val dayN = LongArray(7)
        val dayU = LongArray(7)

        fun recordSession(meta: AppMeta, rawStart: Long, rawEnd: Long) {
            if (rawEnd <= rawStart) return
            val end = min(rawEnd, rawStart + MAX_SINGLE_SESSION_MS)
            val cat = categoryOf(meta)

            // Accumulate into 7-day buckets
            for (d in 0..6) {
                if (end <= dayStarts[d] || rawStart >= dayEnds[d]) continue
                val ov = overlapMs(rawStart, end, dayStarts[d], dayEnds[d])
                if (ov > 0L) {
                    when (cat) {
                        "P" -> dayP[d] += ov
                        "U" -> dayU[d] += ov
                        else -> dayN[d] += ov
                    }
                }
            }

            // Accumulate into Today per-app & hourly buckets
            if (end > startOfToday) {
                val todayOv = overlapMs(rawStart, end, startOfToday, now)
                if (todayOv > 0L) {
                    todayAppMs[meta.packageName] = (todayAppMs[meta.packageName] ?: 0L) + todayOv
                    for (b in 0..4) {
                        if (end <= bucketStarts[b] || rawStart >= bucketEnds[b]) continue
                        val bOv = overlapMs(rawStart, end, bucketStarts[b], bucketEnds[b])
                        if (bOv > 0L) {
                            when (cat) {
                                "P" -> bucketP[b] += bOv
                                "U" -> bucketU[b] += bOv
                                else -> bucketN[b] += bOv
                            }
                        }
                    }
                }
            }
        }

        // Single-pass queryEvents across the last 7 days (replaces 12 separate queries)
        val activeStart = HashMap<String, Long>(16)
        val events = usm.queryEvents(dayStarts[0], now)
        if (events != null) {
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                // Close all foreground sessions when the screen turns off so locked time is never counted
                if (event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                    for ((openPkg, started) in activeStart) {
                        val openMeta = appMap[openPkg] ?: continue
                        if (event.timeStamp >= started) {
                            recordSession(openMeta, started, event.timeStamp)
                        }
                    }
                    activeStart.clear()
                    continue
                }

                val pkg = event.packageName ?: continue
                val meta = appMap[pkg] ?: continue

                when (event.eventType) {
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                        activeStart[pkg] = event.timeStamp
                    }
                    UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                        val started = activeStart.remove(pkg)
                        if (started != null && event.timeStamp >= started) {
                            recordSession(meta, started, event.timeStamp)
                        }
                    }
                }
            }
        }
        for ((pkg, started) in activeStart) {
            val meta = appMap[pkg] ?: continue
            if (now > started) {
                recordSession(meta, started, now)
            }
        }

        // Build todayApps JSON array
        val todayApps = JSONArray()
        todayAppMs.entries
            .mapNotNull { (pkg, ms) ->
                val mins = (ms / 60000.0).roundToInt()
                val meta = appMap[pkg]
                if (mins >= 1 && meta != null) meta to mins else null
            }
            .sortedByDescending { it.second }
            .forEach { (meta, mins) ->
                todayApps.put(JSONObject().apply {
                    put("id", meta.packageName)
                    put("packageName", meta.packageName)
                    put("name", meta.name)
                    put("code", meta.code)
                    put("minutesToday", mins)
                    put("category", categoryOf(meta))
                })
            }
        result.put("todayApps", todayApps)

        // Build charts JSON
        val charts = JSONObject()

        val todayBuckets = JSONArray()
        for (b in 0..4) {
            todayBuckets.put(JSONObject().apply {
                put("p", (bucketP[b] / 60000.0).roundToInt())
                put("n", (bucketN[b] / 60000.0).roundToInt())
                put("u", (bucketU[b] / 60000.0).roundToInt())
            })
        }
        charts.put("today", JSONObject().apply {
            put("labels", JSONArray(listOf("6a", "12p", "4p", "8p", "Now")))
            put("data", todayBuckets)
        })

        val d7Data = JSONArray()
        for (d in 0..6) {
            d7Data.put(JSONObject().apply {
                put("p", (dayP[d] / 60000.0).roundToInt())
                put("n", (dayN[d] / 60000.0).roundToInt())
                put("u", (dayU[d] / 60000.0).roundToInt())
            })
        }
        charts.put("7d", JSONObject().apply {
            put("labels", d7Labels)
            put("data", d7Data)
        })

        // Single queryUsageStats call for 28-day (4-week) summary
        val startOf28DaysAgo = (startOfTodayCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -27)
        }.timeInMillis
        val weekP = LongArray(4)
        val weekN = LongArray(4)
        val weekU = LongArray(4)

        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOf28DaysAgo, now)
        stats?.forEach { st ->
            val ms = st.totalTimeInForeground
            if (ms <= 0L) return@forEach
            val meta = appMap[st.packageName] ?: return@forEach
            val refTs = if (st.lastTimeUsed > startOf28DaysAgo) st.lastTimeUsed else st.firstTimeStamp
            val wIdx = (((refTs - startOf28DaysAgo) / ONE_WEEK_MS).toInt()).coerceIn(0, 3)
            when (categoryOf(meta)) {
                "P" -> weekP[wIdx] += ms
                "U" -> weekU[wIdx] += ms
                else -> weekN[wIdx] += ms
            }
        }

        val d30Data = JSONArray()
        for (w in 0..3) {
            d30Data.put(JSONObject().apply {
                put("p", (weekP[w] / 60000.0).roundToInt())
                put("n", (weekN[w] / 60000.0).roundToInt())
                put("u", (weekU[w] / 60000.0).roundToInt())
            })
        }
        charts.put("30d", JSONObject().apply {
            put("labels", JSONArray(listOf("W1", "W2", "W3", "W4")))
            put("data", d30Data)
        })

        result.put("charts", charts)
        return result.toString()
    }

    @Suppress("DEPRECATION")
    fun getTodayAppMinutes(context: Context, targetPackage: String): Int {
        if (!hasUsageStatsPermission(context)) return 0
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return 0
        val now = System.currentTimeMillis()
        val startOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        var totalMs = 0L
        var activeStart = -1L
        val events = usm.queryEvents(startOfToday, now) ?: return 0
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                if (activeStart > 0L && event.timeStamp >= activeStart) {
                    totalMs += min(event.timeStamp - activeStart, MAX_SINGLE_SESSION_MS)
                    activeStart = -1L
                }
                continue
            }
            if (event.packageName != targetPackage) continue
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> activeStart = event.timeStamp
                UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    if (activeStart > 0L && event.timeStamp >= activeStart) {
                        totalMs += min(event.timeStamp - activeStart, MAX_SINGLE_SESSION_MS)
                        activeStart = -1L
                    }
                }
            }
        }
        if (activeStart > 0L && now > activeStart) {
            totalMs += min(now - activeStart, MAX_SINGLE_SESSION_MS)
        }
        return (totalMs / 60000.0).roundToInt()
    }
}
