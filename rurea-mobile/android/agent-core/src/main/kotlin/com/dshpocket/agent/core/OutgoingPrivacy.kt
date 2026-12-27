package com.dshpocket.agent.core

import java.net.URLDecoder
import java.text.Normalizer

/**
 * Finds contact and identity data on its way to a web page or another app. A page can read a field while it is being
 * filled, so asking only at the submit button is too late. Bare names and addresses have no shape to recognise:
 * [wantedBy] covers the fields that say they want them.
 */
object OutgoingPrivacy {
    private const val MOBILE = """(?:\+?86[ .-]?)?1[3-9]\d[ .-]?\d{4}[ .-]?\d{4}|0[5-9]0[ .-]?\d{4}[ .-]?\d{4}"""
    private const val ABROAD = """\+\d(?:[ .()-]{0,2}\d){7,14}(?!\d)"""
    private val phone = Regex("""(?<!\d)(?<!\d\.)(?:$MOBILE)(?!\d)|$ABROAD""")
    private val phoneInUrl = Regex("""(?<!\w)(?:$MOBILE)(?!\w)|$ABROAD""")
    private val landline = Regex("""(?<!\d)0\d{1,4}-\d{1,4}-?\d{3,8}(?!\d)""")
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.(?!(?i:png|jpe?g|webp|gif|svg|js|css)\b)[A-Za-z]{2,}""")
    private val identity = Regex("""(?<![\dA-Za-z])\d{6}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?![\dA-Za-z])""")
    private val card = Regex("""(?<!\d)[3-6]\d{3}(?:[ -]?\d){11,15}(?!\d)""")

    private val personalField = Regex("手机|手機|电话|電話|邮箱|郵箱|邮件地址|メール|地址|住址|住所|姓名|氏名|身份证|身分證|护照|護照|证件|生日|出生")
    private val personalWords = setOf("phone", "tel", "telephone", "mobile", "cellphone", "email", "mail", "address", "addr",
        "street", "surname", "birthday", "birthdate", "birth", "dob", "passport", "ssn")
    private val personalNames = listOf("firstname", "lastname", "fullname", "realname", "yourname")
    private val otherField = Regex("(?i)搜索|搜寻|搜尋|查找|検索|网址|網址|search|query|website|url|(?:web|ip|mac)[ _-]?address")
    private val wordBreak = Regex("[^A-Za-z]+|(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

    fun inText(value: String?): Boolean {
        val text = plain(value) ?: return false
        return phone.containsMatchIn(text) || email.containsMatchIn(text) || identity.containsMatchIn(text) ||
            landline.findAll(text).any { match -> match.value.count(Char::isDigit) in 10..12 } ||
            card.findAll(text).any { validCard(it.value.filter(Char::isDigit)) }
    }

    /** Addresses are full of long numbers, so only what cannot be an item or post number counts. */
    fun inUrl(value: String?): Boolean {
        val raw = value?.takeIf { it.isNotBlank() } ?: return false
        val text = plain(runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)) ?: return false
        return phoneInUrl.containsMatchIn(text) || email.containsMatchIn(text) ||
            identity.findAll(text).any { validIdentity(it.value) }
    }

    /** True when a field asks for a phone number, an address, a name or the like. */
    fun wantedBy(vararg labels: String?): Boolean {
        val shown = labels.mapNotNull { it?.substringAfterLast('/')?.takeIf(String::isNotBlank) }
        if (shown.any(otherField::containsMatchIn)) return false
        return shown.any { label ->
            val words = label.split(wordBreak).filter { it.isNotEmpty() }.map { it.lowercase(java.util.Locale.ROOT) }
            personalField.containsMatchIn(label) || words.any { it in personalWords } ||
                words.joinToString("").let { joined -> personalNames.any(joined::contains) }
        }
    }

    private fun plain(value: String?): String? =
        value?.takeIf { it.isNotBlank() }?.let { Normalizer.normalize(it, Normalizer.Form.NFKC) }

    private fun validCard(digits: String): Boolean = digits.length in 15..19 &&
        digits.reversed().mapIndexed { index, digit ->
            val number = digit - '0'
            if (index % 2 == 0) number else (number * 2).let { if (it > 9) it - 9 else it }
        }.sum() % 10 == 0

    private fun validIdentity(value: String): Boolean {
        val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
        val sum = weights.indices.sumOf { (value[it] - '0') * weights[it] }
        return "10X98765432"[sum % 11] == value.last().uppercaseChar()
    }
}
