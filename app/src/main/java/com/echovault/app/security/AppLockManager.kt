package com.echovault.app.security

import android.content.Context
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.bouncycastle.crypto.generators.SCrypt

internal class AppLockManager(
    context: Context,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    val isEnabled: Boolean
        get() = preferences.getBoolean(KEY_ENABLED, false)

    val hasPin: Boolean
        get() = preferences.contains(KEY_SALT) && preferences.contains(KEY_PIN_HASH)

    fun configurePin(pin: CharArray, confirmation: CharArray) {
        try {
            require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all(Char::isDigit)) {
                "App PIN must contain 6 to 12 digits."
            }
            require(pin.contentEquals(confirmation)) { "App PIN entries do not match." }
            val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
            val pinHash = derive(pin, salt)
            try {
                preferences.edit()
                    .putString(KEY_SALT, encode(salt))
                    .putString(KEY_PIN_HASH, encode(pinHash))
                    .putBoolean(KEY_ENABLED, true)
                    .putInt(KEY_FAILURE_COUNT, 0)
                    .remove(KEY_LOCKED_UNTIL)
                    .apply()
            } finally {
                salt.fill(0)
                pinHash.fill(0)
            }
        } finally {
            pin.fill('\u0000')
            confirmation.fill('\u0000')
        }
    }

    fun verifyPin(pin: CharArray): Boolean {
        try {
            val now = nowMillis()
            val lockedUntil = preferences.getLong(KEY_LOCKED_UNTIL, 0)
            if (lockedUntil > now) {
                val seconds = ((lockedUntil - now + 999) / 1_000).coerceAtLeast(1)
                throw IllegalStateException("Too many attempts. Try again in $seconds seconds.")
            }
            if (!isEnabled || pin.size !in MIN_PIN_LENGTH..MAX_PIN_LENGTH || !pin.all(Char::isDigit)) {
                recordFailedAttempt(now)
                return false
            }
            val salt = preferences.getString(KEY_SALT, null)?.let(::decode)
                ?: throw IllegalStateException("App PIN data is unavailable. Disable and set up the lock again.")
            val expectedHash = preferences.getString(KEY_PIN_HASH, null)?.let(::decode)
                ?: throw IllegalStateException("App PIN data is unavailable. Disable and set up the lock again.")
            val actualHash = derive(pin, salt)
            return try {
                val matches = MessageDigest.isEqual(expectedHash, actualHash)
                if (matches) {
                    preferences.edit()
                        .putInt(KEY_FAILURE_COUNT, 0)
                        .remove(KEY_LOCKED_UNTIL)
                        .apply()
                } else {
                    recordFailedAttempt(now)
                }
                matches
            } finally {
                salt.fill(0)
                expectedHash.fill(0)
                actualHash.fill(0)
            }
        } finally {
            pin.fill('\u0000')
        }
    }

    fun disable() {
        preferences.edit()
            .remove(KEY_ENABLED)
            .remove(KEY_SALT)
            .remove(KEY_PIN_HASH)
            .remove(KEY_FAILURE_COUNT)
            .remove(KEY_LOCKED_UNTIL)
            .apply()
    }

    private fun recordFailedAttempt(now: Long) {
        val failures = preferences.getInt(KEY_FAILURE_COUNT, 0) + 1
        val editor = preferences.edit()
        if (failures >= MAX_FAILED_ATTEMPTS) {
            editor.putInt(KEY_FAILURE_COUNT, 0)
                .putLong(KEY_LOCKED_UNTIL, now + LOCKOUT_MILLIS)
        } else {
            editor.putInt(KEY_FAILURE_COUNT, failures)
        }
        editor.apply()
    }

    private fun derive(pin: CharArray, salt: ByteArray): ByteArray {
        val encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(pin))
        val bytes = ByteArray(encoded.remaining())
        encoded.get(bytes)
        return try {
            SCrypt.generate(bytes, salt, SCRYPT_N, SCRYPT_R, SCRYPT_P, HASH_BYTES)
        } finally {
            bytes.fill(0)
        }
    }

    private fun encode(value: ByteArray): String =
        Base64.getEncoder().withoutPadding().encodeToString(value)

    private fun decode(value: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (exception: IllegalArgumentException) {
        throw IllegalStateException("App PIN data is damaged.", exception)
    }

    private companion object {
        const val PREFERENCES_NAME = "echovault_private_preferences"
        const val KEY_ENABLED = "app_lock_enabled"
        const val KEY_SALT = "app_lock_salt"
        const val KEY_PIN_HASH = "app_lock_pin_hash"
        const val KEY_FAILURE_COUNT = "app_lock_failure_count"
        const val KEY_LOCKED_UNTIL = "app_lock_locked_until"
        const val MIN_PIN_LENGTH = 6
        const val MAX_PIN_LENGTH = 12
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_MILLIS = 30_000L
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
        const val SCRYPT_N = 32_768
        const val SCRYPT_R = 8
        const val SCRYPT_P = 1
    }
}

internal class OnboardingPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    val hasAcceptedConsent: Boolean
        get() = preferences.getInt(KEY_CONSENT_VERSION, 0) >= CURRENT_CONSENT_VERSION

    fun acceptConsent() {
        preferences.edit().putInt(KEY_CONSENT_VERSION, CURRENT_CONSENT_VERSION).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "echovault_private_preferences"
        const val KEY_CONSENT_VERSION = "accepted_consent_version"
        const val CURRENT_CONSENT_VERSION = 1
    }
}
