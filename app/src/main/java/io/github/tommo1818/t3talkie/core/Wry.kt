package io.github.tommo1818.t3talkie.core

/**
 * T3 Talkie knows what it is: a way to leave your desk without leaving your desk.
 * The jokes are about that habit. They stay out of questions, errors and anything being confirmed.
 */
object Wry {
    private val greetings = listOf(
        "Carry on with what you were doing. I'll talk over it.",
        "You're away from your desk. Well done. Anyway.",
        "Your day, now with a running commentary.",
        "The agents said they'd be fine without you. We both know that isn't the point.",
        "Think of this as a break. Nobody else will.",
    )

    fun greeting(seed: Long) = greetings[Math.floorMod(seed, greetings.size.toLong()).toInt()]

    fun checkIns(n: Int) = when (n) {
        0 -> "No check-ins yet. Suspiciously healthy."
        1 -> "1 check-in. You could stop here."
        in 2..4 -> "$n check-ins. Whatever you were doing has noticed."
        in 5..9 -> "$n check-ins. You were meant to be doing something else."
        in 10..19 -> "$n check-ins. You've brought the desk with you."
        else -> "$n check-ins. The agents would like some space."
    }

    fun recap(minutes: Int, checkIns: Int) = when {
        minutes < 2 -> "That was barely worth starting."
        checkIns == 0 -> "Not one check-in. Who are you?"
        checkIns >= minutes -> "$checkIns check-ins in $minutes minutes. Everything else was incidental."
        else -> "$checkIns check-in${if (checkIns == 1) "" else "s"} in $minutes minutes. You did something else as well, presumably."
    }

    fun roundup(minutes: Int) = when (minutes) {
        0 -> "Off. We'll see how long that lasts."
        5 -> "Every 5 minutes. No judgement. Some judgement."
        10 -> "Every 10 minutes. The recommended dose, according to us."
        20 -> "Every 20 minutes. Showing real restraint."
        else -> "Every $minutes minutes. Practically a retreat."
    }
}
