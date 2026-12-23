package io.github.tommo1818.sidetone

/** Decides from loudness alone when someone has stopped talking, or never started. */
class SpeechEnd(private val waitMs: Long, private val silenceMs: Long) {
    private var floor = Double.NaN
    private var elapsed = 0L
    private var loudRun = 0L
    private var quiet = 0L
    private var spoke = false

    fun done(loudness: Double, ms: Long): Boolean {
        elapsed += ms
        // Follows the background down quickly and up slowly, so wind or traffic doesn't count as speech.
        floor = when {
            floor.isNaN() -> loudness
            loudness < floor -> floor * 0.7 + loudness * 0.3
            // Slower still once talking, or a long steady sentence would become the background.
            spoke -> floor * 0.9985 + loudness * 0.0015
            else -> floor * 0.995 + loudness * 0.005
        }
        val loud = loudness > maxOf(floor * 2.2, 180.0)
        if (loud) {
            loudRun += ms
            quiet = 0
            if (loudRun >= 160) spoke = true
        } else {
            loudRun = 0
            quiet += ms
        }
        return if (spoke) quiet >= silenceMs else elapsed >= waitMs
    }
}
