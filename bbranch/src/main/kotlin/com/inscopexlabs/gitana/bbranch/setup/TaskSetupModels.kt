package com.inscopexlabs.gitana.bbranch.setup

/**
 * The five steps of the guided setup.
 *
 * The order of the steps is the order the operator walks through them, and every step
 * owns the fields it shows (addendum, stage 2).
 */
enum class SetupStep {

    /** The repository and the token of the operator. */
    REPOSITORY,

    /** The title, the objective, the description, the template and the success criteria of the task. */
    TASK,

    /** The list of the files the task has to deliver. */
    DELIVERABLES,

    /** What the agent of the operator is able to do. */
    CAPABILITIES,

    /** The summary of the task and the publication of the contract. */
    REVIEW;

    /** The name of the step as the contract and the issues use it. */
    val wireName: String get() = name.lowercase()

    /** The step that follows this one, or null when this is the last step. */
    fun next(): SetupStep? = entries.getOrNull(ordinal + 1)

    /** The step that comes before this one, or null when this is the first step. */
    fun previous(): SetupStep? = entries.getOrNull(ordinal - 1)
}

/**
 * What the agent of the operator is able to do.
 *
 * The question is asked in plain language, and the answer decides how the output can
 * arrive (addendum, stage 2, step 4).
 */
enum class AgentCapability {

    /** The agent runs git and pushes to the repository itself. This is tier A. */
    RUNS_GIT,

    /** The agent can only reply with text. This is tier C (structured text envelope). */
    TEXT_ONLY,

    /** The agent can only reply with a unified diff patch. This is tier C (`unified_diff_v1`). */
    PATCH_ONLY,

    /** The agent writes files but cannot use git. This is tier B, which the POC defers. */
    WRITES_FILES,

    /** The operator does not know. Both tiers are allowed and the prompt is written for the safer path. */
    UNSURE;

    /** The tier of the capability. */
    val tier: String
        get() = when (this) {
            RUNS_GIT -> "A"
            WRITES_FILES -> "B"
            TEXT_ONLY, PATCH_ONLY -> "C"
            UNSURE -> "A or C"
        }

    /** True when this Gitana can deliver for this capability. */
    val supported: Boolean
        get() = this != WRITES_FILES
}

/**
 * One file the task has to deliver, as the operator declared it.
 *
 * @property path the repository relative path of the file.
 * @property required true when the task fails without this file.
 * @property description what the file is for, in the words of the operator.
 * @property mediaType the media type of the file, when it is known.
 * @property validator the name of the validator the content has to pass.
 * @property encoding the encoding of the content, when it is known.
 * @property maxBytes the size cap of the file, when the operator set one.
 */
data class DraftDeliverable(
    val path: String = "",
    val required: Boolean = true,
    val description: String = "",
    val mediaType: String? = null,
    val validator: String? = null,
    val encoding: String? = null,
    val maxBytes: Long? = null,
)

/**
 * One small file the operator attached to the task.
 *
 * An input is **data and not an instruction**. The operator is told that, and the prompt
 * of the agent repeats it, so that a file cannot talk the agent out of the contract.
 *
 * @property id the identity of the input inside the draft.
 * @property path the name the input carries in the task.
 * @property content the content of the input.
 * @property digest the digest of the content, when it was computed.
 */
data class DraftInput(
    val id: String,
    val path: String,
    val content: String,
    val digest: String? = null,
) {
    /** The trust of an input. An input is never trusted. */
    val trust: String get() = "untrusted"
}

/**
 * The draft of a task, as the setup wizard collects it.
 *
 * The draft is saved on every change and it survives the closing of the app. It never
 * holds the GitHub token: the credential is never stored inside drafts and is persisted
 * only via the Keystore-backed encrypted credential store when saved (ADD-004).
 *
 * @property id the identity of the draft, which is also the task id of the task.
 * @property executionId the identity of this execution attempt.
 * @property templateId the template the draft started from, when it started from one.
 * @property repository the repository in the owner/name form.
 * @property title the short title of the task.
 * @property objective what the agent has to achieve.
 * @property description the guided description of the task: requirements, constraints and context.
 * @property successCriteria the checklist that the operator confirms at the end.
 * @property deliverables the files the task has to deliver.
 * @property inputs the small files the operator attached.
 * @property capability what the agent of the operator can do.
 * @property executionMaxDurationSeconds the time the agent may take.
 * @property executionMaxAttempts how often the task may be repeated.
 * @property transportAllowed the raw allowlist of the transport, when it was overridden.
 * @property transportPreferred the raw preferred transport, when it was overridden.
 * @property transportFallbackOrder the raw order of the transports, when it was overridden.
 * @property approvedWritePaths the raw approved write paths, when they were overridden.
 * @property deniedPaths the raw denied paths, when they were overridden.
 * @property advancedOpen true when the operator opened the advanced section.
 * @property step the step the operator was on.
 * @property publishedDigest the digest of the published contract, when the contract was published.
 * @property updatedAtMillis epoch milliseconds of the last change of the draft.
 */
data class TaskSetupDraft(
    val id: String,
    val executionId: String = "",
    val templateId: String? = null,
    val repository: String = "",
    val title: String = "",
    val objective: String = "",
    val description: String = "",
    val successCriteria: List<String> = emptyList(),
    val deliverables: List<DraftDeliverable> = emptyList(),
    val inputs: List<DraftInput> = emptyList(),
    val capability: AgentCapability = AgentCapability.UNSURE,
    val executionMaxDurationSeconds: Int = 7200,
    val executionMaxAttempts: Int = 1,
    val transportAllowed: List<String> = emptyList(),
    val transportPreferred: String = "",
    val transportFallbackOrder: List<String> = emptyList(),
    val approvedWritePaths: List<String> = emptyList(),
    val deniedPaths: List<String> = emptyList(),
    val advancedOpen: Boolean = false,
    val step: SetupStep = SetupStep.REPOSITORY,
    val publishedDigest: String? = null,
    val updatedAtMillis: Long = 0,
) {
    /** The repository in the owner/name form, when the operator typed a readable pair. */
    val repositoryRef: Pair<String, String>?
        get() {
            val parts = repository.trim().split("/")
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                return null
            }
            return parts[0] to parts[1]
        }

    /** True when the operator filled in everything that the steps before the review need. */
    val hasDeliverable: Boolean get() = deliverables.any { it.path.isNotBlank() }
}

/**
 * The short description of a saved draft, for the list on the home screen.
 *
 * @property id the identity of the draft.
 * @property title the title of the task, or a placeholder when it has none yet.
 * @property repository the repository of the task, or an empty string.
 * @property step the step the operator was on.
 * @property updatedAtMillis epoch milliseconds of the last change.
 * @property published true when the contract of the draft was published.
 */
data class DraftSummary(
    val id: String,
    val title: String,
    val repository: String,
    val step: SetupStep,
    val updatedAtMillis: Long,
    val published: Boolean,
)

/**
 * One template of the setup wizard.
 *
 * A template pre-fills the objective, the deliverables, the validators and the success
 * criteria, so that a common task needs only a handful of taps (addendum, stage 2).
 *
 * @property id the identity of the template.
 * @property name the name the operator sees.
 * @property title the title the template suggests.
 * @property objective the objective the template suggests.
 * @property description the guided description the template suggests (requirements, constraints, context).
 * @property deliverables the files the template declares.
 * @property successCriteria the checklist the template suggests.
 * @property inputs the small input files the template declares (paths and optional placeholder content).
 * @property approvedWritePaths the approved write paths the template pre-fills.
 * @property deniedPaths the denied paths the template pre-fills.
 * @property deliveryTransport the only delivery transport the template allows; service types use unified_diff_v1.
 * @property builtIn true when the template ships with Gitana.
 * @property serviceType true for a saved service task type: applying it also sets the
 *   description, the inputs, the paths and unified diff only delivery.
 */
data class TaskTemplate(
    val id: String,
    val name: String,
    val title: String,
    val objective: String,
    val description: String = "",
    val deliverables: List<DraftDeliverable>,
    val successCriteria: List<String>,
    val inputs: List<DraftInput> = emptyList(),
    val approvedWritePaths: List<String> = emptyList(),
    val deniedPaths: List<String> = emptyList(),
    val deliveryTransport: String = "unified_diff_v1",
    val builtIn: Boolean = true,
    val serviceType: Boolean = false,
)
