package com.inscopexlabs.gitana.gitbridge.core.limits

/**
 * Numerical limits enforced across the Git bridge.
 *
 * Exposed as an interface so consumers can depend on the contract
 * (dependency injection, Stage 3) and swap implementations in tests
 * or environment‑specific configurations without subclassing.
 *
 * Concrete values are supplied by [DefaultResourceLimits], which
 * mirrors the limits defined in Appendix D of the merged plan.
 */
interface ResourceLimits {

    /** Maximum bytes accepted for an inbound request payload. */
    val maxRequestBytes: Long

    /** Maximum bytes emitted for an outbound response payload. */
    val maxResponseBytes: Long

    /** Maximum bytes per Git protocol frame. */
    val maxFrameBytes: Int

    /** Maximum number of concurrently in‑flight bridge operations. */
    val maxInFlightOperations: Int

    /** Per‑request timeout, in milliseconds. */
    val requestTimeoutMillis: Long

    /** Initial backoff delay, in milliseconds. */
    val backoffInitialMillis: Long

    /** Maximum backoff delay, in milliseconds. */
    val backoffMaxMillis: Long

    /** Multiplier applied on each backoff step (must be > 1.0). */
    val backoffMultiplier: Double
}

/**
 * Default [ResourceLimits] binding.
 *
 * All fields are overridable via constructor so callers (tests,
 * environment overrides, or future configuration sources) can inject
 * tailored values. Validation runs once at construction; invalid
 * configuration fails fast.
 *
 * The default values below reflect the numerical limits in
 * **Appendix D** of `docs/x31/merged-plan.md`. If Appendix D changes,
 * update the defaults here to keep the bridge consistent.
 */
data class DefaultResourceLimits(
    override val maxRequestBytes: Long = 10L * 1024 * 1024,   // 10 MiB
    override val maxResponseBytes: Long = 50L * 1024 * 1024,  // 50 MiB
    override val maxFrameBytes: Int = 1 * 1024 * 1024,        // 1 MiB
    override val maxInFlightOperations: Int = 8,
    override val requestTimeoutMillis: Long = 30_000L,        // 30 s
    override val backoffInitialMillis: Long = 500L,           // 500 ms
    override val backoffMaxMillis: Long = 60_000L,            // 60 s
    override val backoffMultiplier: Double = 2.0
) : ResourceLimits {

    init {
        require(maxRequestBytes > 0) {
            "maxRequestBytes must be > 0 (was $maxRequestBytes)"
        }
        require(maxResponseBytes > 0) {
            "maxResponseBytes must be > 0 (was $maxResponseBytes)"
        }
        require(maxFrameBytes > 0) {
            "maxFrameBytes must be > 0 (was $maxFrameBytes)"
        }
        require(maxInFlightOperations > 0) {
            "maxInFlightOperations must be > 0 (was $maxInFlightOperations)"
        }
        require(requestTimeoutMillis > 0) {
            "requestTimeoutMillis must be > 0 (was $requestTimeoutMillis)"
        }
        require(backoffInitialMillis > 0) {
            "backoffInitialMillis must be > 0 (was $backoffInitialMillis)"
        }
        require(backoffMaxMillis >= backoffInitialMillis) {
            "backoffMaxMillis ($backoffMaxMillis) must be >= " +
                "backoffInitialMillis ($backoffInitialMillis)"
        }
        require(backoffMultiplier > 1.0) {
            "backoffMultiplier must be > 1.0 (was $backoffMultiplier)"
        }
    }
}
