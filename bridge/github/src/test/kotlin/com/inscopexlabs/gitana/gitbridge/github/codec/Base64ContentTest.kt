package com.inscopexlabs.gitana.gitbridge.github.codec

import com.inscopexlabs.gitana.gitbridge.github.GitHubApiVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Base64ContentTest {

    @Test
    fun roundTripsUnicodeOnASingleLine() {
        val content = "héllo ✓\n".repeat(50)
        val encoded = Base64Content.encode(content)
        assertTrue(encoded.none { it.isWhitespace() })
        assertEquals(Base64Content.DecodeResult.Decoded(content), Base64Content.decode(encoded))
    }

    @Test
    fun decodesWrappedAndEmptyPayloads() {
        assertEquals(Base64Content.DecodeResult.Decoded("hello"), Base64Content.decode("aGVs\r\nbG8=\n"))
        assertEquals(Base64Content.DecodeResult.Decoded(""), Base64Content.decode("\n"))
    }

    @Test
    fun rejectsMalformedAndBinaryPayloads() {
        assertTrue(Base64Content.decode("@@@") is Base64Content.DecodeResult.Rejected)
        // 0xFF 0xFE is not valid UTF-8.
        assertTrue(Base64Content.decode("//4=") is Base64Content.DecodeResult.Rejected)
    }

    @Test
    fun apiVersionPinIsWellFormed() {
        assertTrue(GitHubApiVersion.isValidPin)
    }
}
