package org.cheek.secretkeeper

object SensitiveFileDefaults {
    val PATTERNS = listOf(
        ".env", ".env.*", "*.env",
        "*.key", "*.pem", "*.p12", "*.pfx", "*.jks", "*.keystore",
        "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519",
        "credentials.json", "service-account*.json", "secrets.yml", "secrets.yaml",
        "*.tfvars", ".npmrc", ".pypirc", ".netrc", ".htpasswd", "kubeconfig",
    ).joinToString("\n")

    val ALLOW = listOf(".env.example", ".env.sample", ".env.template", ".env.dist", "*.example.env").joinToString("\n")
}

class GlobSet private constructor(private val names: List<Regex>, private val paths: List<Regex>) {
    fun matches(name: String, relativePath: String?): Boolean =
        names.any { it.matches(name) } || (relativePath != null && paths.any { it.matches(relativePath) })

    companion object {
        fun of (patterns: List<String>, ignoreCase: Boolean): GlobSet {
            val names = ArrayList<Regex>()
            val paths = ArrayList<Regex>()
            for (raw in patterns) {
                var pattern = raw.trim().removePrefix("/")
                if (pattern.isEmpty()) continue
                if (pattern.endsWith("/")) pattern += "**"
                val regex = globToRegex(pattern, ignoreCase)
                if ('/' in pattern) paths += regex else names += regex
            }
            return GlobSet(names, paths)
        }

        /** Splits a pattern list into (include, exclude): blank and `#` lines are skipped, `!` lines exclude. */
        fun split(text: String): Pair<List<String>, List<String>> {
            val include = ArrayList<String>()
            val exclude = ArrayList<String>()
            for (raw in text.lines()) {
                val line = raw.trim()
                when {
                    line.isEmpty() || line.startsWith("#") -> continue
                    line.startsWith("!") -> exclude += line.substring(1).trim()
                    else -> include += line
                }
            }
            return include to exclude
        }
    }
}

internal fun globToRegex(glob: String, ignoreCase: Boolean): Regex {
    val out = StringBuilder()
    var inGroup = false
    var i = 0
    while (i < glob.length) {
        val c = glob[i]
        when {
            glob.startsWith("**/", i) -> { out.append("(?:.*/)?"); i += 3; continue }
            glob.startsWith("**", i) -> { out.append(".*"); i += 2; continue }
            c == '*' -> out.append("[^/]*")
            c == '?' -> out.append("[^/]")
            c == '{' -> { out.append("(?:"); inGroup = true }
            c == '}' && inGroup -> { out.append(')'); inGroup = false }
            c == ',' && inGroup -> out.append('|')
            c.isLetterOrDigit() -> out.append(c)
            else -> out.append('\\').append(c)
        }
        i++
    }
    if (inGroup) out.append(')')
    return if (ignoreCase) Regex(out.toString(), RegexOption.IGNORE_CASE) else Regex(out.toString())
}