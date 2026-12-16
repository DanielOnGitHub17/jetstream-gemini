package dev.jetstream.core.device

object AppMatcher {
    private const val MIN_SCORE = 0.6

    /** Best fuzzy match for a spoken or typed app name, or null when nothing is close enough. */
    fun best(query: String, apps: List<AppInfo>): AppInfo? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        return apps
            .map { it to score(q, it) }
            .filter { it.second >= MIN_SCORE }
            .maxWithOrNull(compareBy<Pair<AppInfo, Double>> { it.second }.thenBy { -it.first.label.length })
            ?.first
    }

    internal fun score(normalizedQuery: String, app: AppInfo): Double {
        val label = normalize(app.label)
        if (label.isEmpty()) return 0.0
        if (label == normalizedQuery) return 1.0
        if (app.packageName.equals(normalizedQuery, ignoreCase = true)) return 1.0
        val words = label.split(' ')
        if (normalizedQuery in words) return 0.9
        if (label.startsWith(normalizedQuery) && normalizedQuery.length >= 2) return 0.85
        if (words.any { it.startsWith(normalizedQuery) } && normalizedQuery.length >= 3) return 0.8
        if (label.contains(normalizedQuery) && normalizedQuery.length >= 3) return 0.75
        if (normalizedQuery.contains(label) && label.length >= 4) return 0.7
        val distance = levenshtein(normalizedQuery, label)
        val similarity = 1.0 - distance.toDouble() / maxOf(normalizedQuery.length, label.length)
        return if (similarity >= 0.75) similarity * 0.9 else 0.0
    }

    internal fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
