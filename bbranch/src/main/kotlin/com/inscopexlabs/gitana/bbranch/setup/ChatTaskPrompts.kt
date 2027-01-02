package com.inscopexlabs.gitana.bbranch.setup

/**
 * The two prompts of the task builder: the first asks the chat agent to describe the assignment,
 * the second asks an agent to turn that description into a task package.
 */
object ChatTaskPrompts {

    private val PLACEHOLDER = Regex("""\{\{(TITLE|OBJECTIVE|DESCRIPTION)\}\}""")

    /** The prompt that asks for the title, objective, description and outline. */
    fun brief(): String = load("bbranch-chat-brief-prompt.md")

    /**
     * The template prompt with the three pasted items filled in. One pass, so that pasted text
     * which looks like a placeholder stays as it is.
     */
    fun template(title: String, objective: String, description: String): String =
        PLACEHOLDER.replace(load("bbranch-chat-template-prompt.md")) { match ->
            when (match.groupValues[1]) {
                "TITLE" -> title.trim()
                "OBJECTIVE" -> objective.trim()
                else -> description.trim()
            }
        }

    private fun load(resource: String): String {
        val stream = ChatTaskPrompts::class.java.classLoader?.getResourceAsStream(resource)
        checkNotNull(stream) { "The prompt resource $resource is missing." }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
