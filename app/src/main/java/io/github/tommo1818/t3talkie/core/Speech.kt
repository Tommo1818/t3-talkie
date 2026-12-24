package io.github.tommo1818.t3talkie.core

/** Turns written agent text into something that sounds right when read aloud. */
fun speakable(text: String, maxChars: Int = 600): String {
    val plain = text
        .replace(Regex("```.*?(```|$)", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("https?://\\S+"), "a link")
        .replace(Regex("`([^`]*)`"), "$1")
        .replace(Regex("(?m)^\\s*(#{1,6}|[-*+]|\\d+\\.|>)\\s+"), "")
        .replace(Regex("(?m)^\\s*\\|?[\\s:|-]+\\|?\\s*$"), "")
        .replace("|", ", ")
        .replace(Regex("(?<!\\w)([*_~]{1,3})(\\S(?:.*?\\S)?)\\1(?!\\w)"), "$2")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString(" ") { if (it.last() in ".!?:;,") it else "$it." }
        .replace(Regex("\\s+"), " ").trim()
    if (plain.length <= maxChars) return plain
    val cut = plain.take(maxChars)
    val end = cut.lastIndexOfAny(charArrayOf('.', '!', '?'))
    return if (end > maxChars / 3) cut.take(end + 1) else cut.substringBeforeLast(' ') + "…"
}

fun firstSentences(text: String, count: Int = 2): String =
    speakable(text).split(Regex("(?<=[.!?])\\s+")).take(count).joinToString(" ")

fun spokenQuestion(q: Question): String {
    val text = speakable(q.text)
    if (q.options.isEmpty()) return text
    val names = q.options.map { speakable(it, 120).trimEnd('.') }
    val list = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + ", or " + names.last()
    return "$text Your options are: $list."
}

/** A long text cut in the middle, because reports start with the result and end with what they need. */
fun gist(text: String, maxChars: Int): String =
    if (text.length <= maxChars) text else text.take(maxChars * 2 / 5).trimEnd() + " […] " + text.takeLast(maxChars * 3 / 5).trimStart()

/** The gist without a model: how it starts, and the question it ends on. */
fun headline(text: String): String {
    val start = firstSentences(text)
    val end = speakable(text, Int.MAX_VALUE).split(Regex("(?<=[.!?])\\s+")).last()
    return if (end.endsWith("?") && end !in start) "$start $end" else start
}

/** Splits a long text at sentences, so a press can stop it between them. */
fun chunks(text: String, size: Int = 500): List<String> = speakable(text, Int.MAX_VALUE).split(Regex("(?<=[.!?])\\s+")).fold(mutableListOf<String>()) { all, s ->
    if (all.isNotEmpty() && all.last().length + s.length < size) all[all.lastIndex] += " $s" else all += s
    all
}.filter { it.isNotBlank() }

private val YES = Regex(
    "\\b(yes|yeah|yep|yup|sure|ok|okay|correct|confirm|send|send it|do it|go ahead|go for it|please do|absolutely|definitely|of course|" +
        "that's right|that is right|sounds good|looks good|perfect|affirmative)\\b",
    RegexOption.IGNORE_CASE,
)
private val NO = Regex("\\b(no|nope|nah|don't|do not|cancel|stop|wait|never mind|nevermind|not)\\b", RegexOption.IGNORE_CASE)

/** Only a clear yes counts. "No, don't do it" contains "do it", so any no wins. */
fun isYes(heard: String): Boolean = YES.containsMatchIn(heard.replace('’', '\'')) && !NO.containsMatchIn(heard.replace('’', '\''))

/** A reply to "Shall I?". */
sealed interface Consent {
    data object Yes : Consent
    data object No : Consent
    /** Nothing, or nothing that settles it. Worth asking again. */
    data object Unclear : Consent
    /** They want it, but not like this. */
    data class Change(val words: String) : Consent
}

private val CHANGE = Regex("\\b(but|except|instead|rather|change|make (it|that|them)|also|i meant|should (be|say)|say that|and (?!thank)\\w+ \\w+)\\b", RegexOption.IGNORE_CASE)

fun consent(heard: String?): Consent {
    val t = heard?.replace('’', '\'')?.trim().orEmpty()
    val yes = YES.containsMatchIn(t)
    val no = NO.containsMatchIn(t)
    val change = CHANGE.containsMatchIn(t) && t.split(Regex("\\s+")).size >= 4
    return when {
        change && (yes || no || t.length > 12) -> Consent.Change(t)
        no -> Consent.No
        yes -> Consent.Yes
        else -> Consent.Unclear
    }
}

private val FILLER = Regex("\\b(um+|uh+|er+|so|well|please|then|thanks|thank you|i think|i'd say|i'd go with|i'll go with|let's go with|go with|i'll take|i'd like|choose|pick|the|option|number|one please)\\b|[.,!?]", RegexOption.IGNORE_CASE)
private val ORDINALS = listOf(setOf("first", "first one", "one", "1", "1st"), setOf("second", "second one", "two", "2", "2nd"), setOf("third", "third one", "three", "3", "3rd"), setOf("fourth", "fourth one", "four", "4", "4th"), setOf("fifth", "fifth one", "five", "5", "5th"))

private fun plain(s: String) = s.replace('’', '\'').replace(FILLER, " ").replace(Regex("\\s+"), " ").trim().lowercase()

/** The option meant by a short, unmistakable answer, so it needs no model. Null for anything else. */
fun quickAnswer(said: String, q: Question): String? {
    if (q.multi || q.options.isEmpty()) return null
    val t = plain(said)
    q.options.filter { plain(it) == t && t.isNotEmpty() }.let { if (it.size == 1) return it[0] }
    if (t in setOf("yes", "yeah", "yep", "no", "nope")) {
        val word = if (t.startsWith("y")) "yes" else "no"
        return q.options.filter { plain(it).split(' ').first() == word }.singleOrNull()
    }
    // "Two" could be an amount if the options are amounts.
    if (q.options.any { o -> o.any(Char::isDigit) || ORDINALS.any { set -> set.any { it.length > 1 && it in plain(o).split(' ') } } }) return null
    if (t == "last" || t == "last one") return q.options.last()
    return ORDINALS.indexOfFirst { t in it }.takeIf { it >= 0 }?.let(q.options::getOrNull)
}

enum class Quick { Done, Again, Ramble, CatchUp }

/** Things worth reacting to at once. */
fun quickCommand(said: String): Quick? = when (plain(said)) {
    "never mind", "nevermind", "nothing", "that's all", "that's it", "no", "nope", "stop listening", "forget it", "bye" -> Quick.Done
    "again", "repeat that", "say that again", "repeat", "what", "what was that", "pardon", "come again", "can you repeat that" -> Quick.Again
    "let me ramble", "ramble", "ramble mode", "take a brief", "i want to ramble", "start a ramble", "let me think out loud" -> Quick.Ramble
    "catch me up", "catch up", "what did i miss", "morning catch up" -> Quick.CatchUp
    else -> null
}

private val RISKY = Regex(
    "\\b(delet\\w*|remov\\w*|drop\\w*|wip\\w*|eras\\w*|reset\\w*|revert\\w*|overwrit\\w*|force|push\\w*|merg\\w*|deploy\\w*|publish\\w*|releas\\w*|" +
        "pay\\w*|buy\\w*|purchas\\w*|email\\w*|cancel\\w*|kill\\w*|uninstall\\w*)\\b",
    RegexOption.IGNORE_CASE,
)

/** Speech is easy to mishear, so these are always read back, whatever the host decided. */
fun needsReadBack(message: String): Boolean = RISKY.containsMatchIn(message)
