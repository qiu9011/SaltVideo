package com.salt.video

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object ServerPasswords {
    private const val alias = "network-server-v1"
    private const val provider = "AndroidKeyStore"
    private const val transformation = "AES/GCM/NoPadding"

    @Synchronized
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(provider).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    fun seal(record: NetworkRecord, password: String): NetworkRecord {
        if (password.isEmpty()) return record.copy(sealedPassword = "")
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD(record.identity.toByteArray())
        val encrypted = cipher.doFinal(password.toByteArray())
        check(cipher.iv.size == 12)
        return record.copy(sealedPassword = Base64.getEncoder().encodeToString(cipher.iv + encrypted))
    }

    fun open(record: NetworkRecord): String {
        if (record.sealedPassword.isEmpty()) return ""
        val bytes = Base64.getDecoder().decode(record.sealedPassword)
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(record.identity.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }
}
