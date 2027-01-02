package com.dshpocket.agent.core

/**
 * “我晚上睡前以后都不喝了”: drink what? Seen on a phone: the word was filled in from an older note, and the guess was written down.
 * A sentence like this is noted only when the messages around it say what is meant; otherwise the user is asked. Chinese only, where
 * the thing may simply be left out.
 */
object HalfSaid {
    /** [latest]: the last message of the user. [before]: what was said in this chat shortly before, by both. */
    data class Talk(val latest: String, val before: List<String> = emptyList())

    private val small = Regex("我们|我|你|以后|今后|之后|从今天起|从明天起|从现在起|今天起|开始|现在|每天|每晚|每次|天天|平时|周末|工作日|今天|明天|昨天|早上|早晨|清晨|上午|中午|下午|傍晚|晚上|夜里|半夜|睡觉之?前|睡前|饭前|饭后|" +
        "起床后|对了|那个|其实|反正|绝对|坚决|尽量|千万|必须|一定|可以|不能|不会|不想|不要|不再|再也|记一下|记下来?|记住|记得|记着|帮我|麻烦|一下|[也都就再还又得只能会想要不没别戒少多了的啦吧呢哦呀嘛嗯啊哎唉请帮]")
    private val verb = Regex("[喝吃用买看玩穿去抽碰点订坐听养做戴涂学练打]{1,2}")
    /** Words a note adds around what was said. They name nothing. */
    private val filler = Regex("用户|习惯|偏好|喜好|喜欢|表示|说过|说明|因为|所以|什么|东西|任何|某种|某样|饮品|饮料|食物|具体|对象|未知|不明")

    private fun plain(text: String) = text.filter { it.isLetterOrDigit() }

    /** Whether [text] leaves open what it is about. */
    fun open(text: String): Boolean = verb.matches(plain(text).replace(small, ""))

    /** Whether [note] would be a guess: the message leaves it open, and nothing said before names what the note names. */
    fun guessed(talk: Talk, note: String): Boolean {
        if (!open(talk.latest)) return false
        fun words(text: String) = BuddyMemory.terms(text.replace(small, " ").replace(filler, " ")).filter { it.length > 1 }.toSet()
        return words(note).intersect(talk.before.flatMap { words(it) }.toSet()).isEmpty()
    }

    const val REFUSED = "HALF_SAID: nothing was saved. The last message of the user does not say what it is about, and neither do the messages before it. " +
        "Do not guess it from older notes. Ask in one short question what is meant, and save it after the answer."
}
