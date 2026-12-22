package com.dshpocket.agent.core

/**
 * Hands out the sentences of a reply while the model is still writing it, each one once.
 *
 * The text may start over: a retry repeats it, and the text before a tool call is followed by a new
 * one. Sentences at the same place with the same words are therefore not handed out again.
 */
class VoiceReplyFeed {
    private var said = emptyList<String>()

    /** Sentences of [live] that are complete by now. */
    fun next(live: String): List<String> = take(VoiceSentenceSplitter.complete(live))

    /** What is left of the finished reply. */
    fun finish(answer: String): List<String> = take(VoiceSentenceSplitter.split(answer))

    private fun take(sentences: List<String>): List<String> {
        val known = sentences.zip(said).takeWhile { (a, b) -> a == b }.size
        if (known == sentences.size) return emptyList()
        said = sentences
        return sentences.drop(known)
    }
}
