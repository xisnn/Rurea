package com.dshpocket.agent.core

enum class JournalMood(val word: String) { GOOD("开心"), PLAIN("平常"), TIRED("累"), SAD("难过"), STUCK("不顺") }

/** The face of a pose that was drawn in one piece, and the small signs that go with it, the most fitting one first. */
class JournalFace(val eyes: JournalEyes, val mouth: JournalMouth, vararg val signs: JournalExtra)

/** Without a [face] of its own a pose takes any eyes and any mouth. */
enum class JournalPose(val word: String, val hint: String, val face: JournalFace? = null) {
    OPEN("张开手", "开心、欢迎，别的日子不用"), HAMMER("拿锤子", "动手做东西、修东西"), CARDS("举卡片", "比较、挑选"),
    HIDE("捂眼睛", "不看付款和隐私，难过时偷偷哭"), WRITE("拿笔写", "安静的日子、写字"),
    SQUAT("蹲着画圈圈", "难过、闷闷的", JournalFace(JournalEyes.OPEN, JournalMouth.WAVY, JournalExtra.NONE, JournalExtra.TEARS)),
    HUG("抱紧紧", "难过、想有人陪", JournalFace(JournalEyes.OPEN, JournalMouth.WAVY, JournalExtra.TEARS, JournalExtra.NONE)),
    JUMP("蹦起来", "很开心", JournalFace(JournalEyes.CLOSED, JournalMouth.LAUGH, JournalExtra.STAR, JournalExtra.FLOWER, JournalExtra.NONE)),
    NAP("打瞌睡", "累、很晚", JournalFace(JournalEyes.SLEEPY, JournalMouth.YAWN, JournalExtra.SLEEP)),
    FUSS("干着急", "不顺、乱成一团", JournalFace(JournalEyes.OPEN, JournalMouth.WAVY, JournalExtra.SWEAT, JournalExtra.QUESTION, JournalExtra.NONE)),
    REST("歇一会儿", "安静的日子，吃点喝点", JournalFace(JournalEyes.OPEN, JournalMouth.SMILE, JournalExtra.FLOWER, JournalExtra.NONE)),
    SEARCH("翻找", "查资料、找东西", JournalFace(JournalEyes.OPEN, JournalMouth.ROUND, JournalExtra.QUESTION, JournalExtra.STAR, JournalExtra.NONE)),
}

enum class JournalEyes(val word: String, val hint: String) {
    OPEN("睁眼", "平常"), FOCUSED("认真", "专心做事"), WIDE("惊讶", "意外、担心"), CROSS("生气", "不服气，只能开玩笑时用"),
    SLEEPY("困", "很晚或很累"), CLOSED("闭眼笑", "满足、温柔"), WINK("眨眼", "俏皮"),
}

enum class JournalMouth(val word: String, val hint: String) {
    LAUGH("大笑", "很开心"), SMILE("得意", "浅浅的笑"), WAVY("波浪嘴", "难过、为难、不好意思"), ROUND("小圆嘴", "惊讶、担心"),
    POUT("嘟嘴", "不服气"), YAWN("哈欠", "困"),
}

enum class JournalExtra(val word: String, val hint: String) {
    NONE("无", "安静、难过的日子"), FLOWER("小花", "温柔"), STAR("星星", "办成了"), SWEAT("汗滴", "费了劲、为难"), TEARS("眼泪", "难过、舍不得"),
    QUESTION("问号", "拿不准"), SURPRISE("感叹号", "意外"), ANGER("怒气", "不服气"), SLEEP("瞌睡", "很晚"),
}

data class JournalLook(val pose: JournalPose, val eyes: JournalEyes, val mouth: JournalMouth, val extra: JournalExtra) {
    val words get() = listOf(pose.word, eyes.word, mouth.word, extra.word)
}

/**
 * The companion picks how it looks on a page; this keeps what does not go together off the paper. Nobody smiles on a sad day,
 * arms go up only on a good day, a hammer needs something that was built, and a pose does not come back for some pages when another one fits as well.
 */
object JournalLooks {
    val menu: String
        get() = buildString {
            fun line(name: String, words: List<Pair<String, String>>) =
                append(name).append('：').append(words.joinToString("；") { (word, hint) -> "$word（$hint）" }).append('\n')
            line("动作", JournalPose.entries.map { it.word to it.hint })
            line("眼睛", JournalEyes.entries.map { it.word to it.hint })
            line("嘴", JournalMouth.entries.map { it.word to it.hint })
            line("点缀", JournalExtra.entries.map { it.word to it.hint })
        }.trimEnd()

    /** The face for a mood when the companion chose none, for the poses that take any. */
    private class Plain(val eyes: JournalEyes, val mouth: JournalMouth, val extra: JournalExtra)

    private fun plain(mood: JournalMood) = when (mood) {
        JournalMood.GOOD -> Plain(JournalEyes.OPEN, JournalMouth.LAUGH, JournalExtra.FLOWER)
        JournalMood.PLAIN -> Plain(JournalEyes.OPEN, JournalMouth.SMILE, JournalExtra.FLOWER)
        JournalMood.TIRED -> Plain(JournalEyes.SLEEPY, JournalMouth.SMILE, JournalExtra.SLEEP)
        JournalMood.SAD -> Plain(JournalEyes.WIDE, JournalMouth.WAVY, JournalExtra.NONE)
        JournalMood.STUCK -> Plain(JournalEyes.OPEN, JournalMouth.WAVY, JournalExtra.SWEAT)
    }

    /**
     * [words] as the model wrote them: pose, eyes, mouth, extra. Unknown words count as not chosen.
     * [before] are the looks of the last pages, the newest first.
     */
    fun choose(words: Map<String, String>, mood: JournalMood, kinds: Set<JournalKind>, before: List<JournalLook>): JournalLook {
        val poses = poses(mood, kinds)
        val seen = before.map { it.pose }
        val wishes = listOfNotNull(JournalPose.entries.find { it.word == words["动作"] }?.takeIf { it in poses }) + poses
        val pose = wishes.find { it !in seen } ?: wishes.maxBy { seen.indexOf(it) }
        val sign = JournalExtra.entries.find { it.word == words["点缀"] }?.takeIf { suits(it, mood) }
        pose.face?.let { face ->
            return JournalLook(pose, face.eyes, face.mouth, sign?.takeIf { it in face.signs } ?: face.signs.find { suits(it, mood) } ?: JournalExtra.NONE)
        }
        val plain = plain(mood)
        var eyes = JournalEyes.entries.find { it.word == words["眼睛"] }?.takeIf { it in eyes(mood) } ?: plain.eyes
        var mouth = JournalMouth.entries.find { it.word == words["嘴"] }?.takeIf { it in mouths(mood) } ?: plain.mouth
        if (eyes == JournalEyes.CROSS && (mouth == JournalMouth.LAUGH || mouth == JournalMouth.SMILE)) eyes = JournalEyes.FOCUSED
        if (eyes == JournalEyes.SLEEPY && mouth == JournalMouth.LAUGH) mouth = JournalMouth.SMILE
        if (mouth == JournalMouth.YAWN && eyes != JournalEyes.SLEEPY && eyes != JournalEyes.CLOSED) eyes = JournalEyes.SLEEPY
        return JournalLook(pose, eyes, mouth, sign?.takeIf { suits(it, eyes, mouth) } ?: plain.extra.takeIf { suits(it, eyes, mouth) } ?: JournalExtra.NONE)
    }

    /** The poses that go with the day, the most fitting one first. */
    private fun poses(mood: JournalMood, kinds: Set<JournalKind>): List<JournalPose> {
        // Hands over the eyes look like quiet crying, raised arms like a welcome.
        if (mood == JournalMood.SAD) return listOf(JournalPose.SQUAT, JournalPose.HUG, JournalPose.HIDE, JournalPose.WRITE)
        val deeds = buildList {
            if (JournalKind.PAYMENT in kinds) add(JournalPose.HIDE)
            if (kinds.any { it in BUILT }) add(JournalPose.HAMMER)
            if (JournalKind.SHOPPING in kinds) add(JournalPose.CARDS)
            if (kinds.any { it in LOOKED_UP }) add(JournalPose.SEARCH)
        }
        return when (mood) {
            JournalMood.GOOD -> deeds + listOf(JournalPose.JUMP, JournalPose.OPEN, JournalPose.REST, JournalPose.WRITE)
            JournalMood.TIRED -> listOf(JournalPose.NAP) + deeds + listOf(JournalPose.REST, JournalPose.WRITE)
            JournalMood.STUCK -> (listOf(JournalPose.FUSS) + deeds + listOf(JournalPose.SQUAT, JournalPose.HIDE, JournalPose.WRITE)).distinct()
            else -> deeds + listOf(JournalPose.REST, JournalPose.WRITE, JournalPose.OPEN)
        }
    }

    private fun eyes(mood: JournalMood): Set<JournalEyes> = when (mood) {
        JournalMood.GOOD, JournalMood.PLAIN -> JournalEyes.entries.toSet()
        JournalMood.TIRED -> setOf(JournalEyes.SLEEPY, JournalEyes.CLOSED, JournalEyes.OPEN)
        JournalMood.SAD -> setOf(JournalEyes.WIDE, JournalEyes.OPEN, JournalEyes.SLEEPY)
        JournalMood.STUCK -> setOf(JournalEyes.OPEN, JournalEyes.FOCUSED, JournalEyes.WIDE, JournalEyes.CROSS)
    }

    private fun mouths(mood: JournalMood): Set<JournalMouth> = when (mood) {
        JournalMood.GOOD, JournalMood.PLAIN -> JournalMouth.entries.toSet()
        JournalMood.TIRED -> setOf(JournalMouth.YAWN, JournalMouth.SMILE, JournalMouth.WAVY, JournalMouth.ROUND)
        JournalMood.SAD -> setOf(JournalMouth.WAVY, JournalMouth.ROUND)
        JournalMood.STUCK -> setOf(JournalMouth.WAVY, JournalMouth.ROUND, JournalMouth.POUT)
    }

    private fun suits(extra: JournalExtra, mood: JournalMood) = when (extra) {
        JournalExtra.NONE -> true
        JournalExtra.TEARS -> mood == JournalMood.SAD
        JournalExtra.FLOWER, JournalExtra.STAR -> mood != JournalMood.SAD && mood != JournalMood.STUCK
        else -> mood != JournalMood.SAD
    }

    private fun suits(extra: JournalExtra, eyes: JournalEyes, mouth: JournalMouth) = when (extra) {
        JournalExtra.SLEEP -> (eyes == JournalEyes.SLEEPY || eyes == JournalEyes.CLOSED) && mouth != JournalMouth.LAUGH
        JournalExtra.ANGER -> eyes == JournalEyes.CROSS
        JournalExtra.SURPRISE -> eyes == JournalEyes.WIDE
        else -> true
    }

    private val BUILT = setOf(JournalKind.MINI_APP, JournalKind.CODE)
    private val LOOKED_UP = setOf(JournalKind.SHOPPING, JournalKind.WEB, JournalKind.PHOTO, JournalKind.DOCUMENT)
}
