package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal class FakeTargetStatePort(
    @Volatile var branchHeadSha: String? = "1111111111111111111111111111111111111111",
    @Volatile var fileSha: String? = "2222222222222222222222222222222222222222",
) : DraftTargetStatePort {
    val readCount = AtomicInteger(0)

    override fun readState(session: Session, normalizedPath: String?): DraftTargetState {
        readCount.incrementAndGet()
        return DraftTargetState(branchHeadSha = branchHeadSha, fileSha = fileSha)
    }
}

internal data class DispatchedCommit(
    val session: Session,
    val operation: ToolOperation,
    val digestHex: String,
    val normalizedPath: String?,
    val committedContent: Map<String, DraftFieldValue>,
)

internal class RecordingCommitDispatcher(
    @Volatile var acceptDispatch: Boolean = true,
    private val delegate: ((DispatchedCommit) -> Boolean)? = null,
) : DraftCommitDispatcher {
    val dispatched = CopyOnWriteArrayList<DispatchedCommit>()
    val dispatchCount: Int get() = dispatched.size

    override fun dispatch(
        session: Session,
        operation: ToolOperation,
        digestHex: String,
        normalizedPath: String?,
        committedContent: Map<String, DraftFieldValue>,
    ): Boolean {
        val entry = DispatchedCommit(
            session = session,
            operation = operation,
            digestHex = digestHex,
            normalizedPath = normalizedPath,
            committedContent = committedContent,
        )
        val ok = delegate?.invoke(entry) ?: acceptDispatch
        if (ok) {
            dispatched += entry
        }
        return ok
    }
}

internal data class E7PreviewSnapshot(
    val digestHex: String,
    val path: String?,
    val headSha: String?,
    val fileSha: String?,
    val fields: Map<String, DraftFieldValue>,
)

internal object E7Fixture {

    fun newServiceUnderTest(
        clock: ClockPort = TestClock(1_000_000L),
        agentContentEnabled: (String) -> Boolean = { true },
        partIds: () -> String = deterministicPartIds(),
        targetStatePort: DraftTargetStatePort? = null,
        commitDispatcher: DraftCommitDispatcher? = null,
    ): DraftCommandService = DraftCommandService(
        clock = clock,
        agentContentEnabled = agentContentEnabled,
        partIds = partIds,
        targetStatePort = targetStatePort,
        commitDispatcher = commitDispatcher,
    )

    fun deterministicPartIds(): () -> String {
        val counter = AtomicInteger(0)
        return { "prt_${counter.incrementAndGet().toString().padStart(8, '0')}" }
    }

    fun fakeSession(
        sessionId: String = "ses_e7_active",
        state: SessionState = SessionState.ACTIVE,
        operations: Set<ToolOperation> = ToolOperation.entries.toSet(),
        createdAtMillis: Long = 1_000_000L,
        expiresAtMillis: Long = 4_600_000L,
        channel: PlanChannel = PlanChannel.RELAY,
        taskCommitSha: String = "b".repeat(40),
        baseSha: String = "a".repeat(40),
    ): Session {
        val plan = SessionPlan(
            taskId = "task-e7",
            taskRevision = 1,
            repository = REPO,
            baseBranch = "main",
            slug = "task-e7",
            operations = operations,
            readablePaths = listOf(DIRECTORY),
            steps = operations.map { PlanStep(it) },
            limits = PlanLimits(),
            lifetimeSeconds = 3_600L,
            channel = channel,
        )
        val grant = SessionGrant(BootstrapReceipt(plan, baseSha = baseSha, taskCommitSha = taskCommitSha))
        return Session(
            id = sessionId,
            grant = grant,
            state = state,
            createdAtMillis = createdAtMillis,
            expiresAtMillis = expiresAtMillis,
            latestExpiryMillis = expiresAtMillis,
        )
    }

    fun draftByteSize(draft: SessionDraft?): Int = draft?.sizeBytes() ?: 0

    /**
     * Serializes the complete observable state and byte payloads of [draft] so tests can prove
     * byte-for-byte identity before and after refused mutations.
     */
    fun snapshotDraftBytes(draft: SessionDraft?): ByteArray {
        if (draft == null) return byteArrayOf()
        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        out.writeUTF(draft.sessionId)
        out.writeUTF(draft.operation.wireName)
        out.writeUTF(draft.state.name)
        out.writeLong(draft.lastModifiedMillis)
        out.writeUTF(draft.digest ?: "<null>")
        out.writeUTF(draft.previewPath ?: "<null>")
        out.writeUTF(draft.previewHeadSha ?: "<null>")
        out.writeUTF(draft.previewFileSha ?: "<null>")
        val names = draft.fieldNames().sorted()
        out.writeInt(names.size)
        for (name in names) {
            out.writeUTF(name)
            when (val value = draft.get(name)) {
                is DraftFieldValue.Scalar -> {
                    out.writeByte(1)
                    val bytes = value.value.toByteArray(Charsets.UTF_8)
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                is DraftFieldValue.Parts -> {
                    out.writeByte(2)
                    out.writeInt(value.parts.size)
                    for (part in value.parts) {
                        out.writeUTF(part.id)
                        out.writeInt(part.payload.size)
                        out.write(part.payload)
                    }
                }
                null -> out.writeByte(0)
            }
        }
        out.flush()
        return baos.toByteArray()
    }

    fun previewThenCapture(
        service: DraftCommandService,
        session: Session,
    ): E7PreviewSnapshot {
        val result = service.handle(
            session = session,
            command = "preview",
            seq = service.nextSeq(session.id),
        ) as CommandResult.Accepted
        val draft = result.draft!!
        return E7PreviewSnapshot(
            digestHex = result.previewDigest!!,
            path = draft.previewPath,
            headSha = draft.previewHeadSha,
            fileSha = draft.previewFileSha,
            fields = draft.snapshotFields(),
        )
    }

    fun tierAObservations(): List<ProbeObservation> = listOf(
        ProbeObservation("PRB-01", ProbeResult.PASS),
        ProbeObservation("PRB-03", ProbeResult.PASS),
        ProbeObservation("PRB-11", ProbeResult.FAIL),
    )

    fun tierBObservations(): List<ProbeObservation> = listOf(
        ProbeObservation("PRB-01", ProbeResult.PASS),
        ProbeObservation("PRB-03", ProbeResult.PASS),
        ProbeObservation("PRB-11", ProbeResult.PASS),
        ProbeObservation("PRB-04", ProbeResult.FAIL),
    )

    fun tierCObservations(implementationQualified: Boolean = true): List<ProbeObservation> {
        val appProbes = listOf("PRB-01", "PRB-03", "PRB-04", "PRB-05", "PRB-07", "PRB-09", "PRB-11")
            .map { ProbeObservation(it, ProbeResult.PASS) } +
            listOf(ProbeObservation("PRB-06", ProbeResult.PASS, measured = mapOf("max_url_chars" to "900")))
        val implIds = listOf(
            "PRB-13", "PRB-14", "PRB-15", "PRB-16", "PRB-17", "PRB-18", "PRB-19", "PRB-20",
            "PRB-21", "PRB-22", "PRB-23", "PRB-24", "PRB-25", "PRB-26", "PRB-27", "PRB-28",
        )
        val implProbes = if (implementationQualified) {
            implIds.map { ProbeObservation(it, ProbeResult.PASS) }
        } else {
            implIds.dropLast(1).map { ProbeObservation(it, ProbeResult.PASS) } +
                ProbeObservation(implIds.last(), ProbeResult.FAIL)
        }
        return appProbes + implProbes
    }
}
