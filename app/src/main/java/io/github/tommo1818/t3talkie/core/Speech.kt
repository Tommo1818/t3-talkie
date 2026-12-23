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

private val YES = Regex("\\b(yes|yeah|yep|yup|sure|ok|okay|correct|confirm|send it|do it|go ahead|go for it|please do)\\b", RegexOption.IGNORE_CASE)
private val NO = Regex("\\b(no|nope|nah|don't|do not|cancel|stop|wait|never mind|nevermind|not)\\b", RegexOption.IGNORE_CASE)

/** Only a clear yes counts. "No, don't do it" contains "do it", so any no wins. */
fun isYes(heard: String): Boolean = YES.containsMatchIn(heard.replace('’', '\'')) && !NO.containsMatchIn(heard.replace('’', '\''))

private val RISKY = Regex(
    "\\b(delet\\w*|remov\\w*|drop\\w*|wip\\w*|eras\\w*|reset\\w*|revert\\w*|overwrit\\w*|force|push\\w*|merg\\w*|deploy\\w*|publish\\w*|releas\\w*|" +
        "pay\\w*|buy\\w*|purchas\\w*|email\\w*|cancel\\w*|kill\\w*|uninstall\\w*)\\b",
    RegexOption.IGNORE_CASE,
)

/** Speech is easy to mishear, so these are always read back, whatever the host decided. */
fun needsReadBack(message: String): Boolean = RISKY.containsMatchIn(message)
