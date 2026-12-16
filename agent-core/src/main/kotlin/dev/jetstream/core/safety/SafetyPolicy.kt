package dev.jetstream.core.safety

/**
 * Apps the agent must never look at or act inside. Patterns are case-insensitive globs over the
 * package name; `*` matches any run of characters.
 */
class SafetyPolicy(patterns: List<String> = DEFAULT_BLOCKED_PATTERNS) {
    val patterns: List<String> = patterns.map { it.trim() }.filter { it.isNotEmpty() }
    private val regexes = this.patterns.map(::globToRegex)

    fun isBlocked(packageName: String?): Boolean =
        packageName != null && regexes.any { it.matches(packageName) }

    companion object {
        val DEFAULT_BLOCKED_PATTERNS: List<String> = listOf(
            "*bank*",
            "*wallet*",
            "*authenticator*",
            "*.pay",
            "*.pay.*",
            "*payment*",
            "*paypal*",
            "*venmo*",
            "com.squareup.cash",
            "com.zellepay.*",
            "com.revolut.*",
            "com.transferwise.*",
            "com.klarna.*",
            "com.samsung.android.spay*",
            "com.coinbase.*",
            "com.binance.*",
            "com.robinhood.*",
            "com.authy.*",
            "com.duosecurity.*",
            "com.yubico.*",
            "*bitwarden*",
            "*onepassword*",
            "*lastpass*",
            "*dashlane*",
            "*keepass*",
            "*passwordmanager*",
            "com.android.credentialmanager",
        )

        fun parse(text: String): List<String> =
            text.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }

        private fun globToRegex(glob: String): Regex =
            Regex(glob.split('*').joinToString(".*") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    }
}
