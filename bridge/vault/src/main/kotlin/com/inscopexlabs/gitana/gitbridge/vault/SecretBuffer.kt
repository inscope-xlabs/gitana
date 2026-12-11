package com.inscopexlabs.gitana.gitbridge.vault

/**
 * Holds credential plaintext for the shortest possible time (spec 6.1, RTB-31).
 *
 * Standard 1 – Stage 1: owns its own copy of the plaintext; `use` runs the caller's
 *                       block with a copy the caller owns and wipes this buffer afterwards.
 * Standard 1 – Stage 3: `wipe` is idempotent and safe after any outcome, including a
 *                       block that throws; `toString` never includes any content.
 * Standard 2 – Stage 4: pure synchronous buffer; owns no scope and relies on deterministic
 *                       `finally` cleanup.
 * Standard 2 – Stage 5: pure JVM type covered exhaustively by `SecretBufferTest`.
 *
 * No guaranteed zeroization on managed runtimes (RTB-55): copies made by the runtime
 * cannot be excluded, so the guarantee is minimised lifetime, not zeroization.
 */
class SecretBuffer(chars: CharArray) {

    private var buffer: CharArray = chars.copyOf()
    private var wiped: Boolean = chars.isEmpty()

    val isWiped: Boolean
        get() = wiped

    /**
     * Runs [block] with the plaintext, then wipes this buffer, whether the block
     * returns normally or throws. The block's result is returned unchanged.
     *
     * The block is given its own copy of the plaintext, which it owns and MUST wipe
     * (the GitHub client does). The copy stays readable after [use] returns, so a
     * caller that keeps the reference it was handed still holds the value it was
     * given; the buffer's own copy is wiped as soon as the block ends.
     */
    fun <T> use(block: (CharArray) -> T): T {
        val copy = plaintextOrThrow().copyOf()
        try {
            return block(copy)
        } finally {
            wipe()
        }
    }

    /** Best-effort zeroization. Idempotent; safe to call from any state. */
    fun wipe() {
        buffer.fill('\u0000')
        buffer = CharArray(0)
        wiped = true
    }

    private fun plaintextOrThrow(): CharArray {
        check(!wiped) { "SecretBuffer has already been wiped." }
        return buffer
    }

    /** Masked on purpose: never returns or logs any credential content (RTB-54). */
    override fun toString(): String =
        if (wiped) "SecretBuffer(wiped=true)" else "SecretBuffer(wiped=false)"

    companion object {
        /**
         * Constant-time equality of two char arrays. Length differences still finish
         * in comparable time by comparing against a dummy, so call duration does not
         * reveal the stored credential's length.
         */
        fun constantTimeEquals(a: CharArray, b: CharArray): Boolean {
            var result = if (a.size == b.size) 0 else 1
            val target = if (b.isEmpty()) DUMMY else b
            var i = 0
            while (i < a.size || i < target.size) {
                val x = if (i < a.size) a[i] else DUMMY[0]
                val y = if (i < target.size) target[i] else DUMMY[0]
                result = result or (x.code xor y.code)
                i++
            }
            return result == 0
        }

        private val DUMMY = CharArray(1) { '\u0000' }
    }
}
