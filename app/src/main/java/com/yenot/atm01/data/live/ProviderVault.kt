package com.yenot.atm01.data.live

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun interface AtomicWriter {
    fun commit(file: AtomicFile, bytes: ByteArray)

    companion object {
        val system = AtomicWriter { file, bytes ->
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                stream.fd.sync()
                file.finishWrite(stream)
            } catch (failure: Exception) {
                file.failWrite(stream)
                throw failure
            }
        }
    }
}

/** Only ciphertext or quota metadata. AtomicFile may log a failed rename without throwing. */
internal fun AtomicFile.replace(write: (DataOutputStream) -> Unit, writer: AtomicWriter = AtomicWriter.system) {
    val buffer = ByteArrayOutputStream()
    DataOutputStream(buffer).use(write)
    val expected = buffer.toByteArray()
    writer.commit(this, expected)
    DataInputStream(openRead()).use { input ->
        val actual = ByteArray(expected.size)
        input.readFully(actual)
        if (!actual.contentEquals(expected) || input.read() != -1) throw IOException()
    }
}

// Older Android versions may need openRead() to recover the previous generation.
internal fun AtomicFile.hasStoredData() = baseFile.exists() || File(baseFile.path + ".bak").exists()

internal val pollSeconds = listOf(10, 15, 20, 30, 60)
internal fun validToken(value: String) = value.length in 1..4096 && value.all { it.code in 33..126 }

internal class ProviderEdit(val enabled: Boolean, val seconds: Int, val replacement: String? = null,
                            val remove: Boolean = false, val public: PublicOptions? = null,
                            val editFly: Boolean = true)

internal class ProviderVault(
    directory: File,
    private val id: String,
    private val writer: AtomicWriter = AtomicWriter.system
) {
    private val pending = File(directory, "$id.settings.pending")
    private val file = AtomicFile(File(directory, "$id.settings"))
    private val alias = "atm01.live.${directory.name}.$id"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun secret(create: Boolean): SecretKey {
        val existing = store().getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        check(create)
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    private fun aad(enabled: Boolean, seconds: Int) = "$id/1/$enabled/$seconds".toByteArray()

    fun read(): ProviderEdit {
        check(!pending.exists())
        if (!file.hasStoredData()) return ProviderEdit(false, 15)
        return readStored()
    }

    private fun readStored(): ProviderEdit =
        DataInputStream(file.openRead()).use { input ->
            check(input.readInt() == 1)
            val enabled = input.readBoolean()
            val seconds = input.readInt()
            check(seconds in pollSeconds)
            val size = input.readInt()
            check(size == 0 || size in 17..4112)
            val token = if (size == 0) null else {
                val iv = ByteArray(12).also(input::readFully)
                val bytes = ByteArray(size).also(input::readFully)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secret(false), GCMParameterSpec(128, iv))
                cipher.updateAAD(aad(enabled, seconds))
                val plain = cipher.doFinal(bytes)
                try { plain.decodeToString().also { check(validToken(it)) } } finally { plain.fill(0) }
            }
            check(input.read() == -1 && (!enabled || token != null))
            ProviderEdit(enabled, seconds, token)
        }

    fun save(edit: ProviderEdit) {
        require(edit.seconds in pollSeconds)
        val token = if (edit.remove) null else edit.replacement ?: read().replacement
        require(token == null || validToken(token))
        val enabled = edit.enabled && token != null
        // An interrupted change must not silently restore the previous credential.
        try {
            if (!pending.createNewFile() && !pending.isFile) throw IOException()
            if (edit.remove || edit.replacement != null) revoke()
            write(enabled, edit.seconds, token)
            val actual = readStored()
            check(actual.enabled == enabled && actual.seconds == edit.seconds && actual.replacement == token)
            check(pending.delete())
        } catch (_: Exception) {
            invalidate()
            throw IOException()
        }
    }

    fun invalidate() {
        // Independent failure paths if storage or the keystore alone is unavailable.
        runCatching { pending.createNewFile() }
        runCatching { revoke() }
    }

    private fun revoke() {
        val keys = store()
        if (keys.containsAlias(alias)) keys.deleteEntry(alias)
        check(!keys.containsAlias(alias))
    }

    private fun write(enabled: Boolean, seconds: Int, token: String?) {
        file.replace({ out ->
            out.writeInt(1)
            out.writeBoolean(enabled)
            out.writeInt(seconds)
            if (token == null) out.writeInt(0) else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secret(true))
                cipher.updateAAD(aad(enabled, seconds))
                val plain = token.toByteArray()
                val bytes = try { cipher.doFinal(plain) } finally { plain.fill(0) }
                check(cipher.iv.size == 12)
                out.writeInt(bytes.size)
                out.write(cipher.iv)
                out.write(bytes)
            }
        }, writer)
    }
}
