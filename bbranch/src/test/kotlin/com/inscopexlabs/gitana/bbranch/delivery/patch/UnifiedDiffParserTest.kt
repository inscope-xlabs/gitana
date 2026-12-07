package com.inscopexlabs.gitana.bbranch.delivery.patch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedDiffParserTest {

    @Test
    fun `parses multi-file unified diff with add modify and delete`() {
        val diff = """
            --- /dev/null
            +++ b/src/NewFile.kt
            @@ -0,0 +1,2 @@
            +package sample
            +fun added() = 1
            --- a/src/Existing.kt
            +++ b/src/Existing.kt
            @@ -1,3 +1,3 @@
             package sample
            -fun oldName() = 0
            +fun newName() = 2
             // end
            --- a/src/Obsolete.kt
            +++ /dev/null
            @@ -1,2 +0,0 @@
            -package sample
            -fun gone() {}
        """.trimIndent() + "\n"

        val result = UnifiedDiffParser.parse(diff, "cid-1") as PatchParseResult.Success
        assertEquals(3, result.patch.files.size)

        val add = result.patch.files[0]
        assertEquals(PatchChangeKind.ADD, add.kind)
        assertNull(add.oldPath)
        assertEquals("src/NewFile.kt", add.newPath)

        val mod = result.patch.files[1]
        assertEquals(PatchChangeKind.MODIFY, mod.kind)
        assertEquals("src/Existing.kt", mod.effectivePath)
        assertEquals(1, mod.hunks.size)

        val del = result.patch.files[2]
        assertEquals(PatchChangeKind.DELETE, del.kind)
        assertEquals("src/Obsolete.kt", del.oldPath)
        assertNull(del.newPath)
    }

    @Test
    fun `parses multiple hunks and optional matching diff --git headers`() {
        val diff = """
            diff --git a/src/App.kt b/src/App.kt
            index 1111111..2222222 100644
            --- a/src/App.kt
            +++ b/src/App.kt
            @@ -1,2 +1,2 @@
            -val a = 1
            +val a = 10
             val b = 2
            @@ -10,2 +10,3 @@
             val y = 9
            +val z = 11
             val end = true
        """.trimIndent() + "\n"

        val result = UnifiedDiffParser.parse(diff, "cid-2") as PatchParseResult.Success
        assertEquals(1, result.patch.files.size)
        assertEquals(2, result.patch.files.first().hunks.size)
        assertEquals("src/App.kt" to "src/App.kt", result.patch.files.first().diffGitPaths)
    }

    @Test
    fun `normalizes CRLF and tracks no newline at end of file`() {
        val diff = (
            "--- a/notes.txt\r\n" +
                "+++ b/notes.txt\r\n" +
                "@@ -1 +1 @@\r\n" +
                "-old\r\n" +
                "\\ No newline at end of file\r\n" +
                "+new\r\n" +
                "\\ No newline at end of file\r\n"
            )

        val result = UnifiedDiffParser.parse(diff, "cid-3") as PatchParseResult.Success
        val hunk = result.patch.files.single().hunks.single()
        assertTrue(hunk.noNewlineAtOldEnd)
        assertTrue(hunk.noNewlineAtNewEnd)
    }

    @Test
    fun `rejects empty and invalid utf8 payloads`() {
        val empty = UnifiedDiffParser.parse(ByteArray(0), "cid-e") as PatchParseResult.Failure
        assertEquals(PatchRejectionCode.PATCH_EMPTY, empty.rejections.first().code)

        val invalidUtf8 = UnifiedDiffParser.parse(byteArrayOf(0xFF.toByte(), 0xFE.toByte()), "cid-u") as PatchParseResult.Failure
        assertEquals(PatchRejectionCode.PATCH_INVALID_UTF8, invalidUtf8.rejections.first().code)
    }

    @Test
    fun `rejects truncated hunks and malformed syntax`() {
        val truncated = """
            --- a/a.txt
            +++ b/a.txt
            @@ -1,3 +1,3 @@
             line1
            -line2
        """.trimIndent() + "\n"

        val result = UnifiedDiffParser.parse(truncated, "cid-t") as PatchParseResult.Failure
        assertEquals(PatchRejectionCode.PATCH_TRUNCATED, result.rejections.first().code)
    }

    @Test
    fun `rejects format-patch email series`() {
        val formatPatch = """
            From 1234567890abcdef1234567890abcdef12345678 Mon Sep 17 00:00:00 2001
            From: Agent <agent@example.com>
            Subject: [PATCH] change

            --- a/a.txt
            +++ b/a.txt
            @@ -1 +1 @@
            -a
            +b
        """.trimIndent() + "\n"

        val result = UnifiedDiffParser.parse(formatPatch, "cid-fp") as PatchParseResult.Failure
        assertEquals(PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED, result.rejections.first().code)
    }

    @Test
    fun `rejects binary patches`() {
        val binary = """
            diff --git a/icon.png b/icon.png
            new file mode 100644
            index 0000000..1111111
            GIT binary patch
            literal 4
            LcmZQzU|<5P002M$
        """.trimIndent() + "\n"

        val result = UnifiedDiffParser.parse(binary, "cid-bin") as PatchParseResult.Failure
        assertEquals(PatchRejectionCode.PATCH_BINARY_UNSUPPORTED, result.rejections.first().code)
    }

    @Test
    fun `rejects executable mode change, symlink, and submodule entries`() {
        val execMode = """
            diff --git a/run.sh b/run.sh
            old mode 100644
            new mode 100755
            --- a/run.sh
            +++ b/run.sh
            @@ -1 +1 @@
            -echo a
            +echo b
        """.trimIndent() + "\n"
        assertEquals(
            PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
            (UnifiedDiffParser.parse(execMode, "cid-m") as PatchParseResult.Failure).rejections.first().code,
        )

        val symlink = """
            diff --git a/link b/link
            new file mode 120000
            --- /dev/null
            +++ b/link
            @@ -0,0 +1 @@
            +target.txt
        """.trimIndent() + "\n"
        assertEquals(
            PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
            (UnifiedDiffParser.parse(symlink, "cid-s") as PatchParseResult.Failure).rejections.first().code,
        )

        val submodule = """
            diff --git a/sub b/sub
            new file mode 160000
            --- /dev/null
            +++ b/sub
            @@ -0,0 +1 @@
            +Subproject commit 1111111111111111111111111111111111111111
        """.trimIndent() + "\n"
        assertEquals(
            PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
            (UnifiedDiffParser.parse(submodule, "cid-sub") as PatchParseResult.Failure).rejections.first().code,
        )
    }

    @Test
    fun `rejects rename headers and duplicate or case-colliding file sections`() {
        val rename = """
            diff --git a/old.kt b/new.kt
            similarity index 95%
            rename from old.kt
            rename to new.kt
            --- a/old.kt
            +++ b/new.kt
            @@ -1 +1 @@
            -old
            +new
        """.trimIndent() + "\n"
        assertEquals(
            PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED,
            (UnifiedDiffParser.parse(rename, "cid-r") as PatchParseResult.Failure).rejections.first().code,
        )

        val colliding = """
            --- a/src/Hello.kt
            +++ b/src/Hello.kt
            @@ -1 +1 @@
            -a
            +b
            --- a/src/hello.kt
            +++ b/src/hello.kt
            @@ -1 +1 @@
            -c
            +d
        """.trimIndent() + "\n"
        assertEquals(
            PatchRejectionCode.PATCH_DUPLICATE_OR_CONFLICTING_FILE,
            (UnifiedDiffParser.parse(colliding, "cid-c") as PatchParseResult.Failure).rejections.first().code,
        )
    }
}
