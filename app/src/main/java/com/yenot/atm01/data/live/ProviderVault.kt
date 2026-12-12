package com.yenot.atm01.data.live

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun AtomicFile.replace(write: (DataOutputStream) -> Unit) {
    val stream = startWrite()
    try {
        DataOutputStream(stream).also { write(it); it.flush() }
        stream.fd.sync()
        finishWrite(stream)
    } catch (failure: Exception) {
        failWrite(stream)
        throw failure
    }
}

internal val pollSeconds = listOf(10, 15, 20, 30, 60)
internal fun validToken(value: String) = value.length in 1..4096 && value.all { it.code in 33..126 }

internal class ProviderEdit(val enabled: Boolean, val seconds: Int, val replacement: String? = null,
                            val remove: Boolean = false)

internal class ProviderVault(directory: File, private val id: String) {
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
        if (!file.baseFile.exists()) return ProviderEdit(false, 20)
        return java.io.DataInputStream(file.openRead()).use { input ->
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
    }

    fun save(edit: ProviderEdit) {
        require(edit.seconds in pollSeconds)
        val token = if (edit.remove) null else edit.replacement ?: read().replacement
        require(token == null || validToken(token))
        val enabled = edit.enabled && token != null
        file.replace { out ->
            out.writeInt(1)
            out.writeBoolean(enabled)
            out.writeInt(edit.seconds)
            if (token == null) out.writeInt(0) else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secret(true))
                cipher.updateAAD(aad(enabled, edit.seconds))
                val plain = token.toByteArray()
                val bytes = try { cipher.doFinal(plain) } finally { plain.fill(0) }
                check(cipher.iv.size == 12)
                out.writeInt(bytes.size)
                out.write(cipher.iv)
                out.write(bytes)
            }
        }
        if (edit.remove) store().deleteEntry(alias)
    }
}
