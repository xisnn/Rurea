package com.dshpocket.agent.core

import java.util.Locale

/** Derived search data is built only from user-visible, non-credential fields. */
object ChatSearchText {
    private val sensitive = Regex("""(?ix)
        密[码碼钥鑰]|口令|凭[证据]|憑證|验证码|驗證碼|私钥|助记词|脱敏|已遮蔽|
        pass(?:word|phrase|wd)|api[ _-]?key|(?:access|refresh|auth)[ _-]?token|authorization|bearer\s|
        \b(?:pin|otp|secret|credentials?|token|cookie)\b|redacted|masked|\*{3,}|[•●]{3,}|
        -----BEGIN\s|://[^/\s]+:[^/\s]+@|\b(?:sk-|gh[pousr]_|github_pat_|AIza|AKIA|eyJ)[\w.-]{6,}
    """)
    private val longToken = Regex("""\b[A-Za-z\d_+/=-]{30,}\b""")
    // Letters are spelled out: \w covers Chinese on Android but not in the tests on a computer, so "在B站看了3个视频" counted as a key.
    private val mixedSecret = Regex("""(?<![A-Za-z0-9_.!@#$%^&*+=-])(?=[A-Za-z0-9_!@#$%^&*+=-]*[A-Za-z])(?=[A-Za-z0-9_!@#$%^&*+=-]*[0-9])[A-Za-z0-9_!@#$%^&*+=-]{6,}(?![A-Za-z0-9_!@#$%^&*+=-]|\.[A-Za-z0-9_])""")
    private val masked = Regex("""(?i)\b(?:passcode|passwd|pwd|client[_ -]?secret|session[_ -]?id)\b|[＊×]{3,}""")
    private val maskedTail = Regex("""[•●*＊]{2,}[A-Za-z0-9_-]+""")
    private val bold = Regex("""(?<!\*)\*\*([^\s*](?:[^*\n]*[^\s*])?)\*\*(?!\*)""")

    /**
     * "**Total** 79" is bold type, not a hidden number like "**1234". Without this every answer with a bold word counted
     * as private: it left search and memory, and the next turn got "[REDACTED]" in its place. "6222**1234**5678" stays.
     */
    private fun withoutBold(value: String): String = bold.replace(value) { match ->
        fun plain(char: Char?) = char != null && (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9')
        val inside = match.groupValues[1]
        val partOfNumber = inside.all(::plain) &&
            (plain(value.getOrNull(match.range.first - 1)) || plain(value.getOrNull(match.range.last + 1)))
        if (partOfNumber) match.value else inside
    }
    private val safetyDirective = Regex("""(?i)^(?:请)?(?:不要|禁止|不得|严禁)[^\n:=：]{0,32}(?:密码|密钥|凭据|口令)[。！.!]?$|^(?:never|do not) (?:log|store|share|print) (?:any )?(?:passwords?|secrets?|credentials?)[.!]?$""")

    /**
     * For text that only goes back to the model of the running task and is never stored. It must not name a password,
     * code or key. Unlike [safeQuote] it lets item numbers, model names, long addresses and bold prices pass.
     */
    fun safeInRun(value: String): Boolean = !sensitive.containsMatchIn(value) && !masked.containsMatchIn(value) &&
        redactRunCredentials(value) == value || safetyDirective.matches(value.trim())

    fun safe(value: String): Boolean = value.isNotBlank() && !sensitive.containsMatchIn(value) && !longToken.containsMatchIn(value) &&
        !masked.containsMatchIn(value) && redactRunCredentials(value) == value &&
        withoutBold(value).let { !maskedTail.containsMatchIn(it) && !mixedSecret.containsMatchIn(ProductNames.without(it)) }

    private const val GENERATED_ID = "[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}/"
    private val sandboxPrefix = Regex("^(sandbox/)$GENERATED_ID|^(sandbox-outputs/)(?:$GENERATED_ID){2}")
    fun visiblePath(path: String): String = sandboxPrefix.replaceFirst(path, "$1$2")

    fun safeOutputPath(path: String, eligible: (String) -> Boolean): Boolean =
        visiblePath(path).split('/', '\\').all(eligible)

    fun safeJournalLabel(value: String): Boolean = !sensitive.containsMatchIn(value) && !longToken.containsMatchIn(value) &&
        !masked.containsMatchIn(value) && !maskedTail.containsMatchIn(withoutBold(value)) && redactRunCredentials(value) == value

    fun safeQuote(value: String): Boolean = safe(value) || safetyDirective.matches(value.trim())

    // Each Unicode scalar is one FTS4 token. Phrase matching then includes infixes,
    // punctuation and single-character queries on Android versions without FTS5/trigram.
    fun tokens(text: String): String = text.lowercase(Locale.ROOT).codePoints().toArray().joinToString(" ") { "u" + it.toString(16) }
}
