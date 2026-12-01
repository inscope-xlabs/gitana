// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/ports/TestClock.kt
package com.inscopexlabs.gitana.gitbridge.core.ports

/**
 * A clock the test moves by hand.
 *
 * Standard 2 – Stage 5: The clock is injected everywhere it is read, so a test
 *                       states the time it means instead of racing the wall
 *                       clock.
 */
class TestClock(private var current: Long = DEFAULT_NOW_MILLIS) : ClockPort {

    override fun nowMillis(): Long = current

    /** Moves the clock forward by [millis]. */
    fun advance(millis: Long) {
        current += millis
    }

    /** Sets the clock to [millis]. */
    fun set(millis: Long) {
        current = millis
    }

    companion object {
        /** A fixed starting point: 2027-01-15T08:00:00Z. */
        const val DEFAULT_NOW_MILLIS: Long = 1_798_761_600_000L
    }
}
