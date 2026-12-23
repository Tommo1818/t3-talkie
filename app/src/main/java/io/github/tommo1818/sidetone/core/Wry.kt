package io.github.tommo1818.sidetone.core

/**
 * Sidetone knows what it is: a way to leave your desk without leaving your desk.
 * The jokes are about that habit. They stay out of questions, errors and anything being confirmed.
 */
object Wry {
    private val greetings = listOf(
        "Enjoy the trees. I'll talk over them.",
        "You're outside now. Well done. Anyway.",
        "Fresh air and a running commentary. Just as nature intended.",
        "The agents said they'd be fine without you. We both know that isn't the point.",
        "Think of this as a break. Nobody else will.",
    )

    fun greeting(seed: Long) = greetings[Math.floorMod(seed, greetings.size.toLong()).toInt()]

    fun checkIns(n: Int) = when (n) {
        0 -> "No check-ins yet. Suspiciously healthy."
        1 -> "1 check-in. You could stop here."
        in 2..4 -> "$n check-ins. The trees have noticed."
        in 5..9 -> "$n check-ins. This was meant to be a walk."
        in 10..19 -> "$n check-ins. You've brought the desk with you."
        else -> "$n check-ins. The agents would like some space."
    }

    fun roundup(minutes: Int) = when (minutes) {
        0 -> "Off. We'll see how long that lasts."
        5 -> "Every 5 minutes. No judgement. Some judgement."
        10 -> "Every 10 minutes. The recommended dose, according to us."
        20 -> "Every 20 minutes. Showing real restraint."
        else -> "Every $minutes minutes. Practically a retreat."
    }
}
