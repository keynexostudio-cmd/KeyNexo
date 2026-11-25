package com.androidremote.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class KeystoreSecurityLevel {
    STRONGBOX,
    TRUSTED_ENVIRONMENT,
    SOFTWARE,
    UNKNOWN
}

/**
 * Manages the device's non-exportable ECDSA P-256 authentication key and AES-256-GCM
 * trust-store wrapping key inside AndroidKeyStore, with runtime security-level verification.
 */
class DeviceKeystoreManager {

    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    fun ensureSigningKeyExists(): KeystoreSecurityLevel {
        if (!keyStore.containsAlias(SIGNING_KEY_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                SIGNING_KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        val level = inspectSigningKeySecurityLevel()
        Log.i(TAG, "[KEYSTORE] ECDSA P-256 signing key ready (securityLevel=$level)")
        return level
    }

    fun inspectSigningKeySecurityLevel(): KeystoreSecurityLevel {
        return try {
            val entry = keyStore.getEntry(SIGNING_KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
                ?: return KeystoreSecurityLevel.UNKNOWN
            val privateKey: PrivateKey = entry.privateKey
            val factory = KeyFactory.getInstance(privateKey.algorithm, ANDROID_KEYSTORE)
            val keyInfo = factory.getKeySpec(privateKey, KeyInfo::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (keyInfo.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeystoreSecurityLevel.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeystoreSecurityLevel.TRUSTED_ENVIRONMENT
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeystoreSecurityLevel.SOFTWARE
                    else -> KeystoreSecurityLevel.UNKNOWN
                }
            } else {
                @Suppress("DEPRECATION")
                if (keyInfo.isInsideSecureHardware) {
                    KeystoreSecurityLevel.TRUSTED_ENVIRONMENT
                } else {
                    KeystoreSecurityLevel.SOFTWARE
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[KEYSTORE] Could not inspect key security level: ${e.message}")
            KeystoreSecurityLevel.UNKNOWN
        }
    }

    fun getPublicKeySpkiBytes(): ByteArray {
        ensureSigningKeyExists()
        val cert = keyStore.getCertificate(SIGNING_KEY_ALIAS)
            ?: throw IllegalStateException("Signing key certificate missing in AndroidKeyStore.")
        return cert.publicKey.encoded
    }

    fun signEcdsaSha256Der(data: ByteArray): ByteArray {
        ensureSigningKeyExists()
        val entry = keyStore.getEntry(SIGNING_KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
            ?: throw IllegalStateException("Signing private key missing in AndroidKeyStore.")
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(entry.privateKey)
        sig.update(data)
        return sig.sign()
    }

    @Synchronized
    private fun getOrCreateWrappingKey(): SecretKey {
        val existing = keyStore.getKey(WRAPPING_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            WRAPPING_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    fun encryptAesGcm(plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        val key = getOrCreateWrappingKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        return iv to ciphertext
    }

    fun decryptAesGcm(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val key = getOrCreateWrappingKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    companion object {
        private const val TAG = "DeviceKeystoreManager"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val SIGNING_KEY_ALIAS = "android_remote_device_auth_ecdsa_v1"
        private const val WRAPPING_KEY_ALIAS = "android_remote_trust_store_aes_v1"
    }
}
