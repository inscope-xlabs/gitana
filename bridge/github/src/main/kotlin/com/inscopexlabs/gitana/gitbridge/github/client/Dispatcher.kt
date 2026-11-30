// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/client/Dispatcher.kt
package com.inscopexlabs.gitana.gitbridge.github.client

/** The dispatchers this module asks to have injected. */
enum class GitHubDispatcher { IO }

/**
 * Standard 2 – Stage 5: Names which dispatcher a constructor parameter expects.
 *                       No injection framework is wired yet, so the annotation
 *                       only marks the parameter; the composition root decides
 *                       how to bind it.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class Dispatcher(val value: GitHubDispatcher)
