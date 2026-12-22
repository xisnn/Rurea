package com.dshpocket.agent.core

import java.io.ByteArrayInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object EncryptedConfiguration {
    // Version 1, one sealed block. Still read, no longer written.
    const val MAX_BYTES = 16 * 1024 * 1024
    private val magic = "RUREA-BACKUP".toByteArray(Charsets.US_ASCII)
    private val headerSize = magic.size + 1 + 16 + 12
    private const val SEGMENT = 1024 * 1024
    private const val LAST = 1 shl 31
    private fun key(password: CharArray, header: ByteArray): ByteArray {
        require(password.size in 1..512) { "请输入备份口令（最多 512 个字符）" }
        val start = magic.size + 1
        val spec = PBEKeySpec(password, header.copyOfRange(start, start + 16), 600_000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    }
    private fun cipher(mode: Int, password: CharArray, header: ByteArray): Cipher {
        val start = magic.size + 1
        val key = key(password, header)
        return try { Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, header.copyOfRange(start + 16, headerSize)))
            updateAAD(header)
        } } finally { key.fill(0) }
    }
    fun encrypt(payload: ByteArray, password: CharArray): ByteArray {
        require(payload.size <= MAX_BYTES - headerSize - 16)
        val saltAndIv = ByteArray(28).also(SecureRandom()::nextBytes)
        val header = magic + byteArrayOf(1) + saltAndIv
        return header + cipher(Cipher.ENCRYPT_MODE, password, header).doFinal(payload)
    }
    fun decrypt(bytes: ByteArray, password: CharArray): ByteArray {
        require(bytes.size in (headerSize + 16)..MAX_BYTES && bytes.copyOfRange(0, magic.size).contentEquals(magic)) { "文件不是有效的 Rurea 备份" }
        require(bytes[magic.size] == 1.toByte()) { "暂不支持此备份版本" }
        return try { cipher(Cipher.DECRYPT_MODE, password, bytes.copyOf(headerSize)).doFinal(bytes, headerSize, bytes.size - headerSize) }
        catch (e: javax.crypto.BadPaddingException) { throw IllegalArgumentException("口令不正确，或备份文件已损坏", e) }
    }

    /** One segment has its own nonce and is bound to its place and to being the last or not. */
    private fun segment(mode: Int, key: SecretKeySpec, header: ByteArray, index: Int, last: Boolean): Cipher {
        val nonce = header.copyOfRange(magic.size + 17, headerSize)
        val number = ByteBuffer.allocate(4).putInt(index).array()
        for (i in 0 until 4) nonce[8 + i] = (nonce[8 + i].toInt() xor number[i].toInt()).toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(header); updateAAD(number); updateAAD(byteArrayOf(if (last) 1 else 0))
        }
    }

    /** Version 2: a stream of sealed segments, so a backup may be far larger than the memory at hand. */
    fun seal(out: OutputStream, password: CharArray): OutputStream {
        val header = magic + byteArrayOf(2) + ByteArray(28).also(SecureRandom()::nextBytes)
        val key = SecretKeySpec(key(password, header), "AES")
        out.write(header)
        return object : FilterOutputStream(out) {
            private val pending = ByteArray(SEGMENT)
            private var filled = 0
            private var index = 0
            private var closed = false
            private fun flushSegment(last: Boolean) {
                val sealed = segment(Cipher.ENCRYPT_MODE, key, header, index++, last).doFinal(pending, 0, filled)
                out.write(ByteBuffer.allocate(4).putInt(if (last) sealed.size or LAST else sealed.size).array())
                out.write(sealed)
                filled = 0
            }
            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                var from = offset
                while (from < offset + length) {
                    if (filled == SEGMENT) flushSegment(last = false)
                    val count = minOf(SEGMENT - filled, offset + length - from)
                    bytes.copyInto(pending, filled, from, from + count)
                    filled += count; from += count
                }
            }
            override fun flush() = Unit
            override fun close() {
                if (closed) return
                closed = true
                try { flushSegment(last = true); out.flush() } finally { pending.fill(0); out.close() }
            }
        }
    }

    class Opened(val version: Int, val content: InputStream)

    private fun InputStream.fill(target: ByteArray): Int {
        var filled = 0
        while (filled < target.size) { val count = read(target, filled, target.size - filled); if (count < 0) break; filled += count }
        return filled
    }

    /** Reads either version. The content of version 1 is the settings JSON, that of version 2 a [BackupArchive]. */
    fun open(input: InputStream, password: CharArray): Opened {
        val header = ByteArray(headerSize)
        require(input.fill(header) == headerSize && header.copyOfRange(0, magic.size).contentEquals(magic)) { "文件不是有效的 Rurea 备份" }
        if (header[magic.size] == 1.toByte()) {
            val rest = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) { val count = input.read(buffer); if (count < 0) break
                require(rest.size() + count + headerSize <= MAX_BYTES) { "备份文件过大" }; rest.write(buffer, 0, count) }
            return Opened(1, ByteArrayInputStream(decrypt(header + rest.toByteArray(), password)))
        }
        require(header[magic.size] == 2.toByte()) { "暂不支持此备份版本，请先更新 Rurea" }
        val key = SecretKeySpec(key(password, header), "AES")
        val segments = object : InputStream() {
            private var plain = ByteArray(0)
            private var at = 0
            private var index = 0
            private var ended = false
            private fun next(): Boolean {
                if (ended) return false
                val prefix = ByteArray(4)
                require(input.fill(prefix) == 4) { "备份文件不完整，可能没有传完" }
                val length = ByteBuffer.wrap(prefix).int
                val last = length and LAST != 0
                val size = length and LAST.inv()
                require(size in 16..SEGMENT + 16) { "备份文件已损坏" }
                val sealed = ByteArray(size)
                require(input.fill(sealed) == size) { "备份文件不完整，可能没有传完" }
                plain = try { segment(Cipher.DECRYPT_MODE, key, header, index, last).doFinal(sealed) }
                catch (e: javax.crypto.BadPaddingException) {
                    throw IllegalArgumentException(if (index == 0) "口令不正确，或备份文件已损坏" else "备份文件已损坏", e)
                }
                index++; at = 0; ended = last
                return true
            }
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                while (at == plain.size) if (!next()) return -1
                val count = minOf(length, plain.size - at)
                plain.copyInto(target, offset, at, at + count)
                at += count
                return count
            }
        }
        return Opened(2, segments)
    }
}
