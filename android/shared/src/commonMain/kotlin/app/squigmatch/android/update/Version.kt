package app.squigmatch.android.update

/**
 * A version such as "8.2.0-beta.1": the numbers before the dash, then the pre-release labels after it.
 * A final release (no labels) sorts after its betas: 8.2.0-beta.2 < 8.2.0.
 */
data class Version(val core: List<Int>, val pre: List<String>) : Comparable<Version> {

    override fun compareTo(other: Version): Int {
        val n = maxOf(core.size, other.core.size)
        for (i in 0 until n) {
            val c = core.getOrElse(i) { 0 }.compareTo(other.core.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        if (pre.isEmpty() || other.pre.isEmpty()) return pre.isEmpty().compareTo(other.pre.isEmpty())
        for (i in 0 until minOf(pre.size, other.pre.size)) {
            val a = pre[i]
            val b = other.pre[i]
            val an = a.toIntOrNull()
            val bn = b.toIntOrNull()
            val c = when {
                an != null && bn != null -> an.compareTo(bn)
                an != null -> -1          // numbers sort before words
                bn != null -> 1
                else -> a.compareTo(b)
            }
            if (c != 0) return c
        }
        return pre.size.compareTo(other.pre.size)
    }

    companion object {
        /** "v8.2.0-beta.1" -> Version; null when the text is not a version. */
        fun parse(text: String): Version? {
            val s = text.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            val dash = s.indexOf('-')
            val corePart = if (dash >= 0) s.substring(0, dash) else s
            val core = corePart.split('.').map { it.toIntOrNull() ?: return null }
            val pre = if (dash >= 0) s.substring(dash + 1).split('.') else emptyList()
            if (pre.any { it.isEmpty() }) return null
            return Version(core, pre)
        }
    }
}
