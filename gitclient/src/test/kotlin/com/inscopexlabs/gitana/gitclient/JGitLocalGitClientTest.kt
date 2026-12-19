package com.inscopexlabs.gitana.gitclient

import com.inscopexlabs.gitana.gitclient.jgit.JGitLocalGitClient
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JGitLocalGitClientTest {

    @Test
    fun publishTree_orphan_writes_files_and_commit() = runBlocking {
        val dir = Files.createTempDirectory("gitana-jgit").toFile()
        dir.deleteOnExit()
        val client = JGitLocalGitClient(dir)
        val result = client.publishTree(
            PublishTreeRequest(
                repository = "local/test",
                branch = "assets/launcher-icons",
                message = "Launcher icons",
                files = listOf(
                    StagedFile("play_store_512.png", byteArrayOf(1, 2, 3)),
                    StagedFile("res/mipmap-hdpi/ic.png", byteArrayOf(4, 5)),
                ),
                base = CommitBase.EMPTY,
            ),
        )
        assertEquals("assets/launcher-icons", result.branch)
        assertTrue(result.commitSha.isNotBlank())
        assertTrue(File(dir, "play_store_512.png").isFile)
        assertTrue(File(dir, "res/mipmap-hdpi/ic.png").isFile)
    }
}
