package com.eithonx.rejoin

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local, encrypted multi-login vault. A single default account is sufficient
 * for most users. Router-specific assignment is entirely optional.
 *
 * Migrates the previous working v1 encrypted credential record in place.
 */
object CredentialVault {
    data class Credentials(val username: String, val password: String)
    data class SavedLogin(val id: String, val label: String, val username: String)

    internal class ResolvedLogin(val id: String, val revision: String, val username: String, val password: String)

    private data class Record(
        val id: String, val label: String, val user: String, val password: String, val revision: String = id
    )
    private data class Vault(val defaultId: String?, val items: List<Record>)

    private const val ALIAS = "campus_autoconnect_aes_v1"
    private const val PREF = "private_auth"
    private const val LEGACY = "encrypted_credentials"
    private const val KEY = "encrypted_accounts_v2"
    private const val MAX_ACCOUNTS = 16

    private fun generateSecretKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    private fun secretKey(create: Boolean, allowRegenerate: Boolean = false): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (ks.containsAlias(ALIAS)) {
            try {
                return (ks.getEntry(ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
            } catch (e: Exception) {
                if (create && allowRegenerate &&
                    (e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException)) {
                    runCatching { ks.deleteEntry(ALIAS) }
                } else {
                    throw e
                }
            }
        }
        if (!create) return null
        return generateSecretKey()
    }

    private fun encrypt(clear: ByteArray, allowRegenerate: Boolean): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(create = true, allowRegenerate = allowRegenerate))
        } catch (e: Exception) {
            if (allowRegenerate &&
                (e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException)) {
                val ks = KeyStore.getInstance("AndroidKeyStore")
                ks.load(null)
                runCatching { ks.deleteEntry(ALIAS) }
                cipher.init(Cipher.ENCRYPT_MODE, generateSecretKey())
            } else {
                throw e
            }
        }
        val packed = cipher.iv + cipher.doFinal(clear)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray? {
        return try {
            val data = Base64.decode(encoded, Base64.DEFAULT)
            if (data.size < 29) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(false),
                GCMParameterSpec(128, data.copyOfRange(0, 12)))
            cipher.doFinal(data.copyOfRange(12, data.size))
        } catch (_: Exception) { null }
    }

    private fun parse(encoded: String): Vault? {
        val bytes = decrypt(encoded) ?: return null
        return try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val data = json.optJSONArray("accounts") ?: return null
            val items = mutableListOf<Record>()
            for (i in 0 until minOf(data.length(), MAX_ACCOUNTS)) {
                val obj = data.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val user = obj.optString("user")
                val pass = obj.optString("password")
                if (id.isBlank() || user.isBlank() || pass.isBlank()) continue
                items.add(Record(id, obj.optString("label").ifBlank { "Wi-Fi login" },
                    user, pass, obj.optString("revision").ifBlank { id }))
            }
            Vault(json.optString("defaultId").takeIf { it.isNotBlank() }, items)
        } catch (_: Exception) { null }
        finally { bytes.fill(0) }
    }

    private fun store(context: Context, state: Vault): Boolean {
        val json = JSONObject().put("version", 2).put("defaultId", state.defaultId ?: "")
        val accounts = JSONArray()
        for (a in state.items) {
            accounts.put(JSONObject().put("id", a.id).put("label", a.label)
                .put("user", a.user).put("password", a.password).put("revision", a.revision))
        }
        json.put("accounts", accounts)
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val isFreshVault = prefs.getString(KEY, null) == null && prefs.getString(LEGACY, null) == null
        val clear = json.toString().toByteArray(Charsets.UTF_8)
        val packed = try { encrypt(clear, allowRegenerate = isFreshVault) } catch (_: Exception) { return false }
        finally { clear.fill(0) }
        return prefs.edit().putString(KEY, packed).commit()
    }

    private fun load(context: Context): Vault? {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val new = prefs.getString(KEY, null)
        if (new != null) return parse(new) // Never overwrite a corrupt vault.

        val legacy = prefs.getString(LEGACY, null) ?: return Vault(null, emptyList())
        val raw = decrypt(legacy) ?: return null
        val creds = try {
            val json = JSONObject(String(raw, Charsets.UTF_8))
            Credentials(json.getString("u"), json.getString("p"))
        } catch (_: Exception) { return null }
        finally { raw.fill(0) }
        val migrated = Vault(null, listOf(Record(UUID.randomUUID().toString(),
            "Wi-Fi login", creds.username, creds.password)))
        val newState = migrated.copy(defaultId = migrated.items[0].id)
        if (!store(context, newState)) return null
        prefs.edit().remove(LEGACY).commit()
        return newState
    }

    @Synchronized
    fun list(context: Context): List<SavedLogin> = load(context)?.items?.map {
        SavedLogin(it.id, it.label, it.user)
    } ?: emptyList()

    @Synchronized
    fun defaultId(context: Context): String? = load(context)?.let { state ->
        state.defaultId?.takeIf { candidate -> state.items.any { it.id == candidate } }
            ?: state.items.firstOrNull()?.id
    }

    @Synchronized
    fun setDefault(context: Context, id: String): Boolean {
        val state = load(context) ?: return false
        if (state.items.none { it.id == id }) return false
        return store(context, state.copy(defaultId = id))
    }

    @Synchronized
    fun upsert(context: Context, id: String?, name: String, user: String, newPassword: String): Boolean {
        val current = load(context) ?: return false
        val label = name.trim().take(48).ifEmpty { "Wi-Fi login" }
        val uid = user.trim()
        if (uid.isEmpty() || uid.length > 128 || newPassword.length > 512) return false
        val existing = current.items.firstOrNull { it.id == id }
        val password = newPassword.ifBlank { existing?.password ?: "" }
        if (password.isEmpty()) return false
        if (existing == null && current.items.size >= MAX_ACCOUNTS) return false
        val entry = if (existing != null && existing.user == uid && existing.password == password)
            existing.copy(label = label)
        else Record(existing?.id ?: UUID.randomUUID().toString(), label, uid, password,
            UUID.randomUUID().toString())
        val next = if (existing != null)
            current.items.map { if (it.id == existing.id) entry else it }
        else current.items + entry
        val selected = current.defaultId ?: next.first().id
        return store(context, Vault(selected, next))
    }

    @Synchronized
    fun remove(context: Context, id: String): Boolean {
        val state = load(context) ?: return false
        if (state.items.none { it.id == id }) return false
        val items = state.items.filterNot { it.id == id }
        val next = items.firstOrNull { it.id == state.defaultId }?.id ?: items.firstOrNull()?.id
        if (!store(context, Vault(next, items))) return false
        context.getSharedPreferences("profile", Context.MODE_PRIVATE).edit()
            .remove(rejectionKey(id))
            .remove(attemptKey(id)).remove(attemptKey(id) + "_revision")
            .remove(failedAttemptKey(id)).remove(failedAttemptKey(id) + "_revision")
            .remove(failedAttemptKey(id) + "_streak")
            .apply()
        TrustedNetworks.unassignDeletedLogin(context, id)
        return true
    }

    @Synchronized
    fun get(context: Context, id: String): Credentials? =
        load(context)?.items?.firstOrNull { it.id == id }?.let {
            Credentials(it.user, it.password)
        }

    @Synchronized
    internal fun resolve(context: Context, profile: TrustedNetworks.Profile): ResolvedLogin? {
        val state = load(context) ?: return null
        val id = LoginSelection.choose(profile.loginId, state.defaultId,
            state.items.map { it.id })
        // An explicitly linked account that has gone missing must never silently
        // submit a different account's password.
        return state.items.firstOrNull { it.id == id }?.let {
            ResolvedLogin(it.id, it.revision, it.user, it.password)
        }
    }

    private fun rejectionKey(id: String) = "login_rejection_$id"
    private fun attemptKey(id: String) = "login_attempt_$id"
    private fun failedAttemptKey(id: String) = "login_failed_attempt_$id"

    internal fun wasRejected(context: Context, login: ResolvedLogin): Boolean =
        context.getSharedPreferences("profile", Context.MODE_PRIVATE)
            .getString(rejectionKey(login.id), null) == login.revision

    @Synchronized
    internal fun recordRejection(context: Context, login: ResolvedLogin, rejected: Boolean) {
        val current = load(context)?.items?.firstOrNull { it.id == login.id } ?: return
        if (current.revision != login.revision) return
        val edit = context.getSharedPreferences("profile", Context.MODE_PRIVATE).edit()
        if (rejected) edit.putString(rejectionKey(login.id), login.revision)
        else edit.remove(rejectionKey(login.id))
        edit.apply()
    }

    internal fun lastAttempt(context: Context, login: ResolvedLogin): Long {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val key = attemptKey(login.id)
        return if (prefs.getString(key + "_revision", null) == login.revision) prefs.getLong(key, 0L)
            else 0L
    }

    internal fun recordAttempt(context: Context, login: ResolvedLogin, time: Long) {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val key = attemptKey(login.id)
        prefs.edit().putLong(key, time).putString(key + "_revision", login.revision)
            .putLong("last_attempt", time)
            .putLong("login_attempts_total", prefs.getLong("login_attempts_total", 0L) + 1L)
            .apply()
    }

    internal fun lastFailedAttempt(context: Context, login: ResolvedLogin): Long {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val key = failedAttemptKey(login.id)
        return if (prefs.getString(key + "_revision", null) == login.revision) prefs.getLong(key, 0L)
            else 0L
    }

    internal fun failureStreak(context: Context, login: ResolvedLogin): Int {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val key = failedAttemptKey(login.id)
        return if (prefs.getString(key + "_revision", null) == login.revision) prefs.getInt(key + "_streak", 0)
            else 0
    }

    internal fun recordFailedAttempt(context: Context, login: ResolvedLogin, time: Long) {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val key = failedAttemptKey(login.id)
        val previousStreak = if (prefs.getString(key + "_revision", null) == login.revision)
            prefs.getInt(key + "_streak", 0) else 0
        prefs.edit()
            .putLong(key, time)
            .putString(key + "_revision", login.revision)
            .putInt(key + "_streak", previousStreak + 1)
            .putBoolean("has_failure_cooldown", true)
            .apply()
    }

    internal fun clearFailedAttempt(context: Context, login: ResolvedLogin) {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val key = failedAttemptKey(login.id)
        val hasRemaining = prefs.all.keys.any { k ->
            k.startsWith("login_failed_attempt_") &&
                !k.endsWith("_revision") && !k.endsWith("_streak") && k != key
        }
        prefs.edit()
            .remove(key)
            .remove(key + "_revision")
            .remove(key + "_streak")
            .putBoolean("has_failure_cooldown", hasRemaining)
            .apply()
    }

    internal fun hasPendingFailureCooldown(context: Context): Boolean =
        context.getSharedPreferences("profile", Context.MODE_PRIVATE)
            .getBoolean("has_failure_cooldown", false)

    fun hasLoginFor(context: Context, profile: TrustedNetworks.Profile): Boolean =
        resolve(context, profile) != null

    @Synchronized
    fun isCorrupted(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val hasStored = prefs.getString(KEY, null) != null || prefs.getString(LEGACY, null) != null
        return hasStored && load(context) == null
    }

    @Synchronized
    fun resetCorrupted(context: Context): Boolean {
        if (!isCorrupted(context)) return false
        clear(context)
        return true
    }

    @Synchronized
    fun hasCredentials(context: Context): Boolean = load(context)?.items?.isNotEmpty() == true

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .remove(KEY).remove(LEGACY).commit()
        context.getSharedPreferences("profile", Context.MODE_PRIVATE)
            .edit().putBoolean("auto_enabled", false).commit()
        TrustedNetworks.resetAllAssignments(context)
        try {
            val store = KeyStore.getInstance("AndroidKeyStore")
            store.load(null)
            if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS)
        } catch (_: Exception) {}
    }
}
