package org.cheek.secretkeeper

/** Value ranges in key/value secret files (.env, ini, yaml, json, npmrc). Lines without a key are hidden whole. */
object ValueRanges {
    private val STRUCTURAL_VALUES = setOf("{", "[", "|", ">", "|-", ">-", "|+", ">+", "{}", "[]", "\"\"", "''")
    private val STRUCTURAL_LINE = Regex("""[\[\]{}(),-]*|\[[^\]]*]""")

    fun find(text: CharSequence): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        var lineStart = 0
        while (lineStart < text.length) {
            var lineEnd = lineStart
            while (lineEnd < text.length && text[lineEnd] != '\n') lineEnd++
            lineValue(text, lineStart, lineEnd)?.let(ranges::add)
            lineStart = lineEnd + 1
        }
        return ranges
    }

    private fun lineValue(text: CharSequence, lineStart: Int, lineEnd: Int): IntRange? {
        var start = lineStart
        var end = lineEnd
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start == end || text[start] == '#' || text[start] == ';') return null

        val separator = separatorIndex(text, start, end)
        if (separator < 0) return if (STRUCTURAL_LINE.matches(text.subSequence(start, end))) null else start until end

        var valueStart = separator + 1
        while (valueStart < end && text[valueStart].isWhitespace()) valueStart++
        var valueEnd = end
        if (valueEnd > valueStart && text[valueEnd - 1] == ',') valueEnd--
        if (valueStart >= valueEnd) return null
        val value = text.subSequence(valueStart, valueEnd).toString()
        // Base64 padding ("AB==") is not a key/value separator.
        if (value.all { it == '=' }) return start until end
        return if (value in STRUCTURAL_VALUES) null else valueStart until valueEnd
    }

    private fun separatorIndex(text: CharSequence, start: Int, end: Int): Int {
        for (i in start until end) {
            val c = text[i]
            if (c == '=') return i
            if (c == ':' && (i + 1 == end || text[i + 1].isWhitespace())) return i
        }
        return -1
    }
}
