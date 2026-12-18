package com.still.app.youtube

enum class ChannelVerdict {
    PRODUCTIVE,
    UNPRODUCTIVE,
    NEUTRAL
}

data class ClassificationResult(
    val verdict: ChannelVerdict,
    val reason: String
)

class YouTubeClassifier(
    private val whitelist: Set<String>,
    private val blacklist: Set<String>
) {
    private val productiveKeywords = listOf(
        "physics", "chemistry", "math", "maths", "mathematics", "jee", "neet",
        "cbse", "ncert", "class 12", "class 11", "board exam", "lecture",
        "one shot", "derivation", "revision", "pyq", "formula", "calculus",
        "organic", "inorganic", "electrostatics", "magnetism", "optics",
        "tutorial", "programming", "coding", "kotlin", "java", "python", "sql",
        "mysql", "linux", "algorithm", "academy", "wallah", "education",
        "study", "science", "iit", "mit", "stanford", "explainer", "course",
        "solved", "numericals", "sample paper"
    )

    private val unproductiveKeywords = listOf(
        "vlog", "prank", "meme", "roast", "reaction", "gameplay", "bgmi",
        "pubg", "clash of clans", "mech arena", "highlights", "drama",
        "gossip", "funny", "comedy", "shorts", "edits", "sigma", "troll",
        "unboxing", "challenge", "try not to laugh", "trailer", "clip",
        "podcast clips", "celebrity", "rank push", "clutch", "montage"
    )

    fun classify(channelName: String, videoTitle: String): ClassificationResult {
        val ch = channelName.trim().lowercase()
        val title = videoTitle.trim().lowercase()
        val combined = "$ch $title"

        if (ch.isNotBlank() && whitelist.any { ch.contains(it.lowercase()) }) {
            return ClassificationResult(ChannelVerdict.PRODUCTIVE, "Whitelisted channel")
        }

        if (ch.isNotBlank() && blacklist.any { ch.contains(it.lowercase()) }) {
            return ClassificationResult(ChannelVerdict.UNPRODUCTIVE, "Blocked channel")
        }

        val productiveHits = productiveKeywords.count { combined.contains(it) }
        val unproductiveHits = unproductiveKeywords.count { combined.contains(it) }

        return when {
            productiveHits > unproductiveHits ->
                ClassificationResult(ChannelVerdict.PRODUCTIVE, "Educational topic detected")
            unproductiveHits > productiveHits ->
                ClassificationResult(ChannelVerdict.UNPRODUCTIVE, "Entertainment/distraction detected")
            else ->
                ClassificationResult(ChannelVerdict.NEUTRAL, "Unclassified content")
        }
    }
}
