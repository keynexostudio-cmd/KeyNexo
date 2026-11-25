package com.androidremote.data.security

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID

data class TrustedReceiverRecord(
    val receiverId: String,
    val pinnedServerSpkiSha256: String,
    val clientDeviceId: String,
    val keyAlias: String,
    val displayName: String,
    val pairedAtEpochMs: Long,
    val isPendingCommit: Boolean = false,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Stores trusted Windows receiver SPKI fingerprints and the client's stable deviceId encrypted
 * at rest with an AndroidKeyStore AES-256-GCM key, in a dedicated prefs file excluded from backup.
 */
class TrustedReceiverStore(
    context: Context,
    private val keystoreManager: DeviceKeystoreManager
) {
    private val prefs = context.applicationContext.getSharedPreferences(SECURITY_PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun getOrCreateClientDeviceId(): String = synchronized(lock) {
        val existing = prefs.getString(KEY_CLIENT_DEVICE_ID, null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_CLIENT_DEVICE_ID, created).commit()
        created
    }

    fun getTrustedReceiver(receiverId: String): TrustedReceiverRecord? = synchronized(lock) {
        val clean = receiverId.trim()
        if (clean.isEmpty()) return null
        loadAllLocked().firstOrNull { it.receiverId.equals(clean, ignoreCase = true) }
    }

    fun getAllTrustedReceivers(): List<TrustedReceiverRecord> = synchronized(lock) {
        loadAllLocked()
    }

    fun saveTrustedReceiver(record: TrustedReceiverRecord): Boolean = synchronized(lock) {
        val current = loadAllLocked().toMutableList()
        current.removeAll { it.receiverId.equals(record.receiverId, ignoreCase = true) }
        current.add(record)
        persistAllLocked(current)
    }

    fun markCommitted(receiverId: String): Boolean = synchronized(lock) {
        val clean = receiverId.trim()
        if (clean.isEmpty()) return false
        val current = loadAllLocked().toMutableList()
        val idx = current.indexOfFirst { it.receiverId.equals(clean, ignoreCase = true) }
        if (idx < 0) return false
        if (!current[idx].isPendingCommit) return true
        current[idx] = current[idx].copy(isPendingCommit = false)
        persistAllLocked(current)
    }

    fun removeTrustedReceiver(receiverId: String): Boolean = synchronized(lock) {
        val clean = receiverId.trim()
        if (clean.isEmpty()) return false
        val current = loadAllLocked().toMutableList()
        val removed = current.removeAll { it.receiverId.equals(clean, ignoreCase = true) }
        if (removed) {
            persistAllLocked(current)
        }
        removed
    }

    private fun loadAllLocked(): List<TrustedReceiverRecord> {
        val ivB64 = prefs.getString(KEY_TRUST_IV, null) ?: return emptyList()
        val ctB64 = prefs.getString(KEY_TRUST_CT, null) ?: return emptyList()
        return try {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val plain = keystoreManager.decryptAesGcm(iv, ct)
            val arr = JSONArray(String(plain, StandardCharsets.UTF_8))
            val out = ArrayList<TrustedReceiverRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val rid = obj.optString("receiverId").trim()
                val spki = obj.optString("pinnedServerSpkiSha256").trim().lowercase()
                val cid = obj.optString("clientDeviceId").trim()
                if (rid.isNotEmpty() && spki.length == 64 && cid.isNotEmpty()) {
                    out.add(
                        TrustedReceiverRecord(
                            receiverId = rid,
                            pinnedServerSpkiSha256 = spki,
                            clientDeviceId = cid,
                            keyAlias = obj.optString("keyAlias", DeviceKeystoreManager.SIGNING_KEY_ALIAS),
                            displayName = obj.optString("displayName", rid),
                            pairedAtEpochMs = obj.optLong("pairedAtEpochMs", 0L),
                            isPendingCommit = obj.optBoolean("isPendingCommit", false),
                            schemaVersion = obj.optInt("schemaVersion", TrustedReceiverRecord.CURRENT_SCHEMA_VERSION)
                        )
                    )
                }
            }
            out
        } catch (e: Exception) {
            Log.e(TAG, "[TRUST_STORE] Error decrypting trusted receivers: ${e.message}")
            emptyList()
        }
    }

    private fun persistAllLocked(records: List<TrustedReceiverRecord>): Boolean {
        return try {
            val arr = JSONArray()
            for (r in records) {
                val obj = JSONObject()
                obj.put("receiverId", r.receiverId)
                obj.put("pinnedServerSpkiSha256", r.pinnedServerSpkiSha256.lowercase())
                obj.put("clientDeviceId", r.clientDeviceId)
                obj.put("keyAlias", r.keyAlias)
                obj.put("displayName", r.displayName)
                obj.put("pairedAtEpochMs", r.pairedAtEpochMs)
                obj.put("isPendingCommit", r.isPendingCommit)
                obj.put("schemaVersion", r.schemaVersion)
                arr.put(obj)
            }
            val plainBytes = arr.toString().toByteArray(StandardCharsets.UTF_8)
            val (iv, ct) = keystoreManager.encryptAesGcm(plainBytes)
            prefs.edit()
                .putString(KEY_TRUST_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_TRUST_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
                .commit()
        } catch (e: Exception) {
            Log.e(TAG, "[TRUST_STORE] Error persisting trusted receivers: ${e.message}")
            false
        }
    }

    companion object {
        private const val TAG = "TrustedReceiverStore"
        const val SECURITY_PREFS_NAME = "android_remote_security_prefs"
        private const val KEY_CLIENT_DEVICE_ID = "client_device_id"
        private const val KEY_TRUST_IV = "trusted_receivers_iv"
        private const val KEY_TRUST_CT = "trusted_receivers_ct"
    }
}
