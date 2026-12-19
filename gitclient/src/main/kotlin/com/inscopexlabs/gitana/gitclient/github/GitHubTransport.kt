package com.inscopexlabs.gitana.gitclient.github

/** Minimal HTTP transport fixed to api.github.com (or a test double). */
fun interface GitHubApiTransport {
    suspend fun send(method: String, path: String, body: String? = null): GitHubApiResponse
}

data class GitHubApiResponse(
    val status: Int,
    val body: String,
) {
    val isSuccessful: Boolean get() = status in 200..299
}

/**
 * Default transport using [java.net.HttpURLConnection].
 *
 * [tokenProvider] is invoked per request so the token is not stored on the client.
 */
class UrlConnectionGitHubTransport(
    private val tokenProvider: () -> String,
    private val apiRoot: String = "https://api.github.com",
    private val userAgent: String = "gitana-gitclient",
    private val apiVersion: String = "2022-11-28",
) : GitHubApiTransport {

    override suspend fun send(method: String, path: String, body: String?): GitHubApiResponse {
        val url = java.net.URL(apiRoot.trimEnd('/') + path)
        val connection = (url.openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", apiVersion)
            setRequestProperty("User-Agent", userAgent)
            val token = tokenProvider()
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        return GitHubApiResponse(status, text)
    }
}
