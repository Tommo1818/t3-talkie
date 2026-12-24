package io.github.tommo1818.t3talkie.core

/** How the user wants to hear about things. Talk works in all of them. */
enum class Tell { Voice, Both, Notifications }

enum class Buzz { NeedsYou, Finished }

/** A question that can be answered from the screen. */
data class Open(
    val requestId: String,
    val questionId: String,
    val threadTitle: String,
    val text: String,
    val options: List<String> = emptyList(),
    val multi: Boolean = false,
    /** Whether the user's own words are allowed. */
    val custom: Boolean = true,
    /** Questions waiting behind this one. */
    val more: Int = 0,
    /** Blank where the walk or page already knows it. */
    val threadId: String = "",
)

data class Alert(
    val kind: Kind,
    /** A later alert with the same key replaces this one. */
    val key: String,
    val title: String,
    val text: String,
    val question: Open? = null,
    /** The thread a typed reply goes to. */
    val replyTo: String? = null,
    /** Where in T3 to deal with it, when that can't be done here. */
    val link: String? = null,
    /** The thread it is about, for opening it. */
    val threadId: String? = null,
) {
    enum class Kind { NeedsYou, Update, Problem }
}

/** The silent side of the phone: buzzes and notifications. */
interface Signals {
    fun buzz(b: Buzz) {}
    fun alert(a: Alert) {}
    fun clear(key: String) {}
}

/** Something the user tapped or typed: an answer if [requestId] is set, or else a message for [threadId]. */
data class Tap(
    val requestId: String? = null,
    val questionId: String? = null,
    val picks: List<Int> = emptyList(),
    val text: String = "",
    val threadId: String? = null,
)
