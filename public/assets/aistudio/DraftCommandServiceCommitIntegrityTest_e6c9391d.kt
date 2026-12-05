/**
 * E7 — Commit integrity: exact approved content is exactly what is
 * dispatched, and head/file movement between preview and commit prevents
 * mutation.
 *
 * Plan reference: §12 "Deficiencies" bullet 4; §12 "Required tests" bullets
 * 9, 10.
 *
 * Proves:
 *   - the content approved at preview is byte-for-byte what is dispatched at commit
 *   - the preview digest matches a digest recomputed at commit
 *   - the normalized path captured at preview is what is dispatched
 *   - the branch head captured at preview is re-checked at commit; if moved, refusal
 *   - the file hash captured at preview is re-checked at commit; if moved, refusal
 *
 * This is the "commit is a two-phase commitment" test. It catches:
 *   - a build that captures digest but doesn't recheck
 *   - a build that rechecks head but not file
 *   - a build that rechecks but silently proceeds anyway
 *
 * Depends on D-E7-5 (preview→commit pipeline). If the pipeline does not
 * recheck head or file at commit, item 6's tests will fail — that is a
 * production defect to escalate.
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class DraftCommandServiceCommitIntegrityTest {

    private fun newServiceUnderTest(): FakeDraftCommandService =
        fail("TODO: newServiceUnderTest helper")

    private fun previewThenCapture(_service: FakeDraftCommandService, _session: FakeSession): PreviewSnapshot =
        fail("TODO: previewThenCapture helper — see D-E7-5")

    // ---------------------------------------------------------------
    // Exact content dispatch
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `content dispatched at commit is byte-for-byte the content approved at preview`() = runTest {
        TODO("capture dispatch payload from fakeBridgeService; compare to preview content")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `digest computed at commit equals digest captured at preview`() = runTest {
        TODO("recompute digest on dispatch; assert equal to preview digest")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `normalized path at commit equals normalized path captured at preview`() = runTest {
        TODO("compare path field")
    }

    // ---------------------------------------------------------------
    // Head/file movement between preview and commit
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `branch head moved between preview and commit prevents mutation`() = runTest {
        TODO("preview; advance fakeBranchHead; commit; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `file hash moved between preview and commit prevents mutation`() = runTest {
        TODO("preview; change fakeFile; commit; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `head and file both moved prevents mutation`() = runTest {
        TODO("both changed; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-5")
    fun `head moved but restored to same value does not prevent mutation`() = runTest {
        TODO("advance then reset; assert commit succeeds — positive control")
    }

    // ---------------------------------------------------------------
    // No re-execution on retry
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `retrying commit after a successful commit does not re-dispatch`() = runTest {
        TODO("commit; retry; assert fakeBridgeService.dispatchCount == 1")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `commit refusal error contains no draft content or file path`() = runTest {
        TODO("assert error text does not leak draft bytes, normalized path, or file hash")
    }
}