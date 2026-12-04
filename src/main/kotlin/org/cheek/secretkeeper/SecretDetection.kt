package org.cheek.secretkeeper

import java.util.regex.PatternSyntaxException
import kotlin.math.log2

/** [secretGroup] null = first non-empty capture group, else the whole match (gitleaks semantics). */
data class SecretRule(val id: String, val regex: Regex, val secretGroup: Int? = null, val minEntropy: Double? = null)

data class SecretMatch(val ruleId: String, val start: Int, val end: Int)

data class EntropyOptions(val threshold: Double, val minLength: Int)

data class ParsedRules(val rules: List<SecretRule>, val errors: List<String>)

object SecretDetection {
    const val HIGH_ENTROPY_RULE = "high-entropy-string"

    val BUILT_IN_RULES: List<SecretRule> = listOf(
        SecretRule("private-key", Regex("""-----BEGIN[ A-Z0-9_-]{0,100}PRIVATE KEY(?: BLOCK)?-----[\s\S]*?-----END[ A-Z0-9_-]{0,100}PRIVATE KEY(?: BLOCK)?-----""")),
        SecretRule("aws-access-key-id", Regex("""\b(?:AKIA|ASIA|ABIA|ACCA)[A-Z0-9]{16}\b""")),
        SecretRule("github-token", Regex("""\bgh[pousr]_[A-Za-z0-9]{36,255}\b""")),
        SecretRule("github-fine-grained-token", Regex("""\bgithub_pat_[A-Za-z0-9_]{82}\b""")),
        SecretRule("gitlab-token", Regex("""\bglpat-[A-Za-z0-9_-]{20,}""")),
        SecretRule("slack-token", Regex("""\bxox[abposr]-[A-Za-z0-9-]{10,}""")),
        SecretRule("stripe-secret-key", Regex("""\b[rs]k_live_[A-Za-z0-9]{24,}\b""")),
        SecretRule("google-api-key", Regex("""\bAIza[0-9A-Za-z_-]{35}""")),
        SecretRule("openai-api-key", Regex("""\bsk-(?:proj|svcacct|admin)-[A-Za-z0-9_-]{40,}""")),
        SecretRule("anthropic-api-key", Regex("""\bsk-ant-[a-z]+\d{2}-[A-Za-z0-9_-]{80,}""")),
        SecretRule("jwt", Regex("""\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}""")),
        SecretRule("url-password", Regex("""\b[A-Za-z][A-Za-z0-9+.-]*://[^\s:/@'"]+:([^\s/@'"]+)@""")),
    )

    private val TOKEN = Regex("""[A-Za-z0-9+/_-]+={0,2}""")
    private val PLACEHOLDER = Regex("""(?i)example|dummy|placeholder|changeme|x{5,}|^\$\{|^\{\{""")

    fun scan(text: CharSequence, rules: List<SecretRule>, entropy: EntropyOptions?): List<SecretMatch> {
        val matches = ArrayList<SecretMatch>()
        for (rule in rules) {
            for (result in rule.regex.findAll(text)) {
                val group = secretGroup(result, rule.secretGroup)
                val value = group.value
                if (value.isEmpty() || PLACEHOLDER.containsMatchIn(value)) continue
                if (rule.minEntropy != null && shannonEntropy(value) < rule.minEntropy) continue
                val start = group.range.first
                val end = group.range.last + 1
                if (matches.none { it.start == start && it.end == end }) matches += SecretMatch(rule.id, start, end)
            }
        }
        if (entropy != null) {
            for (token in TOKEN.findAll(text)) {
                val value = token.value
                if (value.length < entropy.minLength) continue
                val start = token.range.first
                val end = token.range.last + 1
                if (matches.any { it.start < end && start < it.end }) continue
                if (value.none(Char::isDigit) || value.none(Char::isLetter) || PLACEHOLDER.containsMatchIn(value)) continue
                if (shannonEntropy(value) >= entropy.threshold) matches += SecretMatch(HIGH_ENTROPY_RULE, start, end)
            }
        }
        matches.sortBy { it.start }
        return matches
    }

    fun shannonEntropy(value: CharSequence): Double {
        if (value.isEmpty()) return 0.0
        val counts = HashMap<Char, Int>()
        for (c in value) counts[c] = (counts[c] ?: 0) + 1
        val length = value.length.toDouble()
        return counts.values.sumOf { count ->
            val p = count / length
            -p * log2(p)
        }
    }

    private val CUSTOM_RULE_LINE = Regex("""^([\w.-]+):\s+(.+)$""")

    /** One rule per line: `id: regex` or a bare regex. */
    fun parseCustomRules(text: String): ParsedRules {
        val rules = ArrayList<SecretRule>()
        val errors = ArrayList<String>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val parts = CUSTOM_RULE_LINE.matchEntire(line)
            val id = parts?.groupValues?.get(1) ?: "custom-${index + 1}"
            val pattern = parts?.groupValues?.get(2) ?: line
            try {
                rules += compileRule(id, pattern, null, null)
            } catch (e: PatternSyntaxException) {
                errors += "Line ${index + 1}: ${e.description}"
            }
        }
        return ParsedRules(rules, errors)
    }

    private val TOML_HEADER = Regex("""^[ \t]*\[\[?[^\]\n]+]]?[ \t]*$""", RegexOption.MULTILINE)
    private val TOML_ID = Regex("^[ \\t]*id[ \\t]*=[ \\t]*\"([^\"\\n]*)\"", RegexOption.MULTILINE)
    private val TOML_REGEX_MULTILINE = Regex("""^[ \t]*regex[ \t]*=[ \t]*'''([\s\S]*?)'''""", RegexOption.MULTILINE)
    private val TOML_REGEX_LITERAL = Regex("""^[ \t]*regex[ \t]*=[ \t]*'([^'\n]*)'""", RegexOption.MULTILINE)
    private val TOML_REGEX_BASIC = Regex("^[ \\t]*regex[ \\t]*=[ \\t]*\"((?:[^\"\\\\\\n]|\\\\.)*)\"", RegexOption.MULTILINE)
    private val TOML_SECRET_GROUP = Regex("""^[ \t]*secretGroup[ \t]*=[ \t]*(\d+)""", RegexOption.MULTILINE)
    private val TOML_ENTROPY = Regex("""^[ \t]*entropy[ \t]*=[ \t]*([0-9]+(?:\.[0-9]+)?)""", RegexOption.MULTILINE)

    /** Reads `[[rules]]` from a gitleaks config. Path-only rules are skipped; per-rule allowlists are ignored. */
    fun parseGitleaksConfig(toml: String): ParsedRules {
        val rules = ArrayList<SecretRule>()
        val errors = ArrayList<String>()
        val headers = TOML_HEADER.findAll(toml).toList()
        headers.forEachIndexed { index, header ->
            if (header.value.trim() != "[[rules]]") return@forEachIndexed
            val body = toml.substring(header.range.last + 1, headers.getOrNull(index + 1)?.range?.first ?: toml.length)
            val pattern = TOML_REGEX_MULTILINE.find(body)?.groupValues?.get(1)
                ?: TOML_REGEX_LITERAL.find(body)?.groupValues?.get(1)
                ?: TOML_REGEX_BASIC.find(body)?.groupValues?.get(1)?.let(::unescapeTomlBasic)
                ?: return@forEachIndexed
            val id = TOML_ID.find(body)?.groupValues?.get(1) ?: "rule-${index + 1}"
            val secretGroup = TOML_SECRET_GROUP.find(body)?.groupValues?.get(1)?.toInt()?.takeIf { it > 0 }
            val minEntropy = TOML_ENTROPY.find(body)?.groupValues?.get(1)?.toDouble()
            try {
                rules += compileRule("gitleaks:$id", goToJavaRegex(pattern), secretGroup, minEntropy)
            } catch (e: PatternSyntaxException) {
                errors += "$id: ${e.description}"
            }
        }
        return ParsedRules(rules, errors)
    }

    private val POSIX_CLASSES = mapOf(
        "alnum" to "\\p{Alnum}", "alpha" to "\\p{Alpha}", "digit" to "\\d", "lower" to "\\p{Lower}",
        "upper" to "\\p{Upper}", "space" to "\\s", "xdigit" to "\\p{XDigit}", "punct" to "\\p{Punct}", "word" to "\\w",
    )

    /** Go RE2 → java.util.regex for the syntax gitleaks configs use. */
    internal fun goToJavaRegex(pattern: String): String {
        var result = pattern.replace("(?P<", "(?<")
        for ((name, replacement) in POSIX_CLASSES) result = result.replace("[:$name:]", replacement)
        return result
    }

    private fun compileRule(id: String, pattern: String, secretGroup: Int?, minEntropy: Double?): SecretRule {
        val regex = Regex(pattern)
        val groupCount = regex.toPattern().matcher("").groupCount()
        return SecretRule(id, regex, secretGroup?.takeIf { it <= groupCount }, minEntropy)
    }

    private fun secretGroup(result: MatchResult, index: Int?): MatchGroup {
        val groups = result.groups
        if (index != null) return groups[index] ?: groups[0]!!
        for (i in 1 until groups.size) groups[i]?.takeIf { it.value.isNotEmpty() }?.let { return it }
        return groups[0]!!
    }

    private fun unescapeTomlBasic(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n' -> append('\n')
                    't' -> append('\t')
                    '"' -> append('"')
                    '\\' -> append('\\')
                    else -> append('\\').append(next)
                }
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }
}
