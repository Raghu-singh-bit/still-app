package com.still.wellbeing

enum class ChannelVerdict {
    PRODUCTIVE,
    UNPRODUCTIVE,
    NEUTRAL
}

data class ChannelClassification(
    val verdict: ChannelVerdict,
    val reason: String
)

object YouTubeChannelClassifier {

    private val productiveKeywords = arrayOf(
        "physics", "chemistry", "math", "maths", "mathematics", "jee", "neet",
        "cbse", "ncert", "class 12", "class 11", "board exam", "lecture",
        "one shot", "derivation", "revision", "pyq", "formula", "calculus",
        "integration", "differentiation", "organic", "inorganic", "electrostatics",
        "magnetism", "optics", "thermodynamics", "kinematics", "mechanics",
        "tutorial", "programming", "coding", "kotlin", "java", "python", "sql",
        "mysql", "linux", "algorithm", "data structure", "academy", "wallah",
        "education", "study", "science", "iit", "mit", "stanford", "explainer",
        "course", "solved", "numericals", "sample paper", "english core", "sir"
    )

    private val unproductiveKeywords = arrayOf(
        "vlog", "prank", "meme", "roast", "reaction", "gameplay", "bgmi",
        "pubg", "clash of clans", "mech arena", "highlights", "drama",
        "gossip", "funny", "comedy", "shorts", "edits", "sigma", "troll",
        "unboxing", "challenge", "try not to laugh", "trailer", "clip",
        "podcast clips", "celebrity", "rank push", "clutch", "montage",
        "livestream", "gaming", "standup", "stand-up", "skit", "parody",
        "anime", "amv", "episode", "manga", "oshi no ko", "b-komachi", "ichigo"
    )

    fun normalizeHandle(s: String): String =
        s.trim().lowercase().removePrefix("@").trim()

    fun classify(
        channelName: String,
        videoTitle: String,
        normalizedWhitelist: Set<String>,
        normalizedBlacklist: Set<String>
    ): ChannelClassification {
        val chRaw = channelName.trim().lowercase()
        val chNorm = normalizeHandle(channelName)
        val title = videoTitle.trim().lowercase()

        if (normalizedWhitelist.isNotEmpty()) {
            for (norm in normalizedWhitelist) {
                if ((chNorm.isNotEmpty() && chNorm.contains(norm)) ||
                    (chNorm.isEmpty() && title.contains(norm))
                ) {
                    return ChannelClassification(ChannelVerdict.PRODUCTIVE, "Whitelisted study channel")
                }
            }
        }

        if (normalizedBlacklist.isNotEmpty() && chNorm.isNotEmpty()) {
            for (norm in normalizedBlacklist) {
                if (chNorm.contains(norm)) {
                    return ChannelClassification(ChannelVerdict.UNPRODUCTIVE, "Blocked channel")
                }
            }
        }

        val combined = if (chRaw.isEmpty()) title else "$chRaw $title"

        var prodHits = 0
        for (kw in productiveKeywords) {
            if (combined.contains(kw)) prodHits++
        }

        var unprodHits = 0
        for (kw in unproductiveKeywords) {
            if (combined.contains(kw)) unprodHits++
        }

        return when {
            prodHits > unprodHits ->
                ChannelClassification(ChannelVerdict.PRODUCTIVE, "Educational content detected")
            unprodHits > prodHits ->
                ChannelClassification(ChannelVerdict.UNPRODUCTIVE, "Distracting / entertainment channel")
            else ->
                ChannelClassification(ChannelVerdict.NEUTRAL, "Unclassified channel")
        }
    }
}
