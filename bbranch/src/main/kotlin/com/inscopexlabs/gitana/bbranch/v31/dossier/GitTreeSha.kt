package com.inscopexlabs.gitana.bbranch.v31.dossier

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * The Git object identities of a tree of files.
 *
 * The freeze gate records the identity of the dossier tree (section 3.5 of the addendum).
 * The identity of a tree is the SHA-1 of the Git tree object that holds it, so the device
 * computes it from the content that it is about to write, and the provider proves the
 * same number later. The computation is the one of Git itself: the entries of a tree are
 * sorted by name, a directory is compared as if its name ended with a separator, and a
 * blob is named by the SHA-1 of its content.
 */
object GitTreeSha {

    /**
     * The SHA-1 of a blob with the given content.
     *
     * @param content the content of the blob.
     * @return the identity of the blob, as forty lower case hexadecimal characters.
     */
    fun blobSha(content: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(header("blob", content.size))
        digest.update(content)
        return hex(digest.digest())
    }

    /**
     * The SHA-1 of the tree that holds the given files.
     *
     * @param files the files of the tree, by their path relative to the root of the tree.
     * @return the identity of the tree, as forty lower case hexadecimal characters.
     */
    fun treeSha(files: Map<String, ByteArray>): String = shaOf(treeOf(files))

    /** One node of the tree: a directory with its blobs and its directories. */
    private class Node {
        val blobs = linkedMapOf<String, ByteArray>()
        val directories = linkedMapOf<String, Node>()
    }

    /** Builds the tree of the given files and returns the identity of its root. */
    private fun treeOf(files: Map<String, ByteArray>): Node {
        val root = Node()
        for ((path, content) in files) {
            val segments = path.split("/").filter { segment -> segment.isNotEmpty() }
            if (segments.isEmpty()) {
                continue
            }
            var node = root
            for (index in 0 until segments.size - 1) {
                val name = segments[index]
                node = node.directories.getOrPut(name) { Node() }
            }
            node.blobs[segments[segments.size - 1]] = content
        }
        return root
    }

    /** Computes the identity of a node and of everything below it. */
    private fun shaOf(node: Node): String {
        val entries = mutableListOf<Triple<String, String, String>>()
        for ((name, content) in node.blobs) {
            entries += Triple(name, "100644", blobSha(content))
        }
        for ((name, child) in node.directories) {
            entries += Triple(name, "40000", shaOf(child))
        }
        val sorted = entries.sortedWith { left, right ->
            val leftKey = if (left.second == "40000") left.first + "/" else left.first
            val rightKey = if (right.second == "40000") right.first + "/" else right.first
            leftKey.compareTo(rightKey)
        }
        val content = ByteArrayOutputStream()
        for ((name, mode, sha) in sorted) {
            content.write(mode.toByteArray(Charsets.UTF_8))
            content.write(' '.code)
            content.write(name.toByteArray(Charsets.UTF_8))
            content.write(0)
            content.write(bytesOf(sha))
        }
        val bytes = content.toByteArray()
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(header("tree", bytes.size))
        digest.update(bytes)
        return hex(digest.digest())
    }

    /** The header of a Git object. */
    private fun header(type: String, size: Int): ByteArray =
        (type + " " + size).toByteArray(Charsets.UTF_8) + byteArrayOf(0)

    /** The twenty raw bytes of a hexadecimal identity. */
    private fun bytesOf(hex: String): ByteArray {
        val bytes = ByteArray(hex.length / 2)
        for (index in bytes.indices) {
            bytes[index] = hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return bytes
    }

    /** The hexadecimal form of a digest. */
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { byte ->
        val value = byte.toInt() and 0xFF
        HEX[value shr 4].toString() + HEX[value and 0x0F]
    }

    /** The digits of the hexadecimal form. */
    private const val HEX: String = "0123456789abcdef"
}
