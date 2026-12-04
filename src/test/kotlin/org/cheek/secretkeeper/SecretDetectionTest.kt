package org.cheek.secretkeeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretDetectionTest {
    @Test
    fun `default patterns flag secret files but not templates or look-alikes`() {
        val (include, exclude) = GlobSet.split(SensitiveFileDefaults.PATTERNS)
        val allow = GlobSet.split(SensitiveFileDefaults.ALLOW).let { (a, b) -> a + b }
        val includeSet = GlobSet.of(include, ignoreCase = false)
        val excludeSet = GlobSet.of(exclude + allow, ignoreCase = false)
        val sensitive = { name: String -> includeSet.matches(name, name) && !excludeSet.matches(name, name) }

        listOf(".env", ".env.local", "prod.env", "server.key", "cert.pem", "id_ed25519", "terraform.tfvars")
            .forEach { assertTrue(it, sensitive(it)) }
        listOf(".env.example", ".envrc", "environment.ts", "id_rsa.pub", "README.md")
            .forEach { assertFalse(it, sensitive(it)) }
    }

    @Test
    fun `path globs match relative paths and name globs match any depth`() {
        val globs = GlobSet.of(listOf("**/secrets/**", "/config/*.yml", "*.pem"), ignoreCase = false)
        assertTrue(globs.matches("a.txt", "secrets/a.txt"))
        assertTrue(globs.matches("a.txt", "deploy/secrets/nested/a.txt"))
        assertTrue(globs.matches("app.yml", "config/app.yml"))
        assertFalse(globs.matches("app.yml", "src/config/app.yml"))
        assertTrue(globs.matches("cert.pem", "deep/dir/cert.pem"))
        assertFalse(globs.matches("cert.pem.txt", "cert.pem.txt"))
    }

    @Test
    fun `built-in rules find secrets and skip documented example keys`() {
        val text = """
            aws_key = "AKIAZ7Q4N2XK8V5LJ3MP"
            docs_key = "AKIAIOSFODNN7EXAMPLE"
            DATABASE_URL=postgres://admin:s3cr3tP4ss@db:5432/app
        """.trimIndent()
        val matches = SecretDetection.scan(text, SecretDetection.BUILT_IN_RULES, null)
        assertEquals(listOf("AKIAZ7Q4N2XK8V5LJ3MP", "s3cr3tP4ss"), matches.map { text.substring(it.start, it.end) })
    }

    @Test
    fun `private keys are matched across lines`() {
        val key = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA\nAB==\n-----END RSA PRIVATE KEY-----"
        val text = "x = 1\n$key\n"
        val matches = SecretDetection.scan(text, SecretDetection.BUILT_IN_RULES, null)
        assertEquals(listOf(key), matches.map { text.substring(it.start, it.end) })
    }

    @Test
    fun `entropy check flags random tokens but not long identifiers`() {
        val options = EntropyOptions(threshold = 4.3, minLength = 24)
        assertEquals(1, SecretDetection.scan("token = \"Zq8vR2mXk9TfL3wYp7HsN4cJb6GdE1uAo5KiW0eQ\"", emptyList(), options).size)
        assertTrue(SecretDetection.scan("val SOME_CONSTANT_NAME_WITH_V2_SUFFIX = 1", emptyList(), options).isEmpty())
    }

    @Test
    fun `gitleaks rules are converted from Go syntax and honour secretGroup`() {
        val toml = """
            [extend]
            useDefault = true

            [[rules]]
            id = "acme-key"
            regex = '''(?i)acme(?P<sep>[_-])key\s*=\s*['"]?([a-z0-9]{32})'''
            secretGroup = 2

            [[rules.allowlists]]
            regexes = ['''ignored''']

            [[rules]]
            id = "pem-files"
            path = '''\.pem$'''

            [[rules]]
            id = "broken"
            regex = '''(unclosed'''
        """.trimIndent()
        val parsed = SecretDetection.parseGitleaksConfig(toml)
        assertEquals(listOf("gitleaks:acme-key"), parsed.rules.map { it.id })
        assertEquals(1, parsed.errors.size)

        val text = "ACME_KEY = 'abcdefghijklmnopqrstuvwxyz012345'"
        val match = SecretDetection.scan(text, parsed.rules, null).single()
        assertEquals("abcdefghijklmnopqrstuvwxyz012345", text.substring(match.start, match.end))
    }

    @Test
    fun `custom rules report invalid regexes with their line`() {
        val parsed = SecretDetection.parseCustomRules("# comment\ninternal-token: itk_[0-9a-f]{16}\n([oops\n")
        assertEquals(listOf("internal-token"), parsed.rules.map { it.id })
        assertTrue(parsed.errors.single().startsWith("Line 3:"))
    }

    @Test
    fun `value ranges hide values but keep keys, comments and structure`() {
        val text = """
            # database
            DB_PASSWORD=hunter2
            export API_KEY = "abc"
            EMPTY=
            URL=https://example.com
            {
              "token": "t0k3n",
            }
            MIIEowIBAAKCAQEA
            AB==
        """.trimIndent()
        val hidden = ValueRanges.find(text).map { text.substring(it.first, it.last + 1) }
        assertEquals(listOf("hunter2", "\"abc\"", "https://example.com", "\"t0k3n\"", "MIIEowIBAAKCAQEA", "AB=="), hidden)
    }
}
