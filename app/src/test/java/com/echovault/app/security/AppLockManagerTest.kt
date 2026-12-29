package com.echovault.app.security

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AppLockManagerTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var nowMillis: AtomicLong
    private lateinit var lockManager: AppLockManager

    @Before
    fun setUp() {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        nowMillis = AtomicLong(1_000L)
        lockManager = AppLockManager(context) { nowMillis.get() }
    }

    @After
    fun tearDown() {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun configuredPinIsHashedAndCanBeVerified() {
        val pin = "123456".toCharArray()
        val confirmation = "123456".toCharArray()

        lockManager.configurePin(pin, confirmation)

        assertTrue(pin.all { it == '\u0000' })
        assertTrue(confirmation.all { it == '\u0000' })
        assertTrue(lockManager.isEnabled)
        assertTrue(lockManager.verifyPin("123456".toCharArray()))
        assertFalse(lockManager.verifyPin("654321".toCharArray()))
        val storedValues = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .all.values
        assertFalse(storedValues.any { it.toString().contains("123456") })
    }

    @Test
    fun fiveFailedAttemptsTriggerTemporaryLockout() {
        lockManager.configurePin("654321".toCharArray(), "654321".toCharArray())
        repeat(5) {
            assertFalse(lockManager.verifyPin("111111".toCharArray()))
        }

        assertThrows(IllegalStateException::class.java) {
            lockManager.verifyPin("654321".toCharArray())
        }
        nowMillis.addAndGet(31_000L)
        assertTrue(lockManager.verifyPin("654321".toCharArray()))
    }

    @Test
    fun pinRequiresSixToTwelveDigitsAndMatchingConfirmation() {
        assertThrows(IllegalArgumentException::class.java) {
            lockManager.configurePin("12345".toCharArray(), "12345".toCharArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            lockManager.configurePin("123456".toCharArray(), "654321".toCharArray())
        }
        assertFalse(lockManager.isEnabled)
    }

    @Test
    fun disablingLockRemovesPinVerifier() {
        lockManager.configurePin("123456".toCharArray(), "123456".toCharArray())

        lockManager.disable()

        assertFalse(lockManager.isEnabled)
        assertFalse(lockManager.hasPin)
    }

    @Test
    fun onboardingConsentRemainsAcceptedAcrossPreferenceReads() {
        val onboarding = OnboardingPreferences(context)

        assertFalse(onboarding.hasAcceptedConsent)
        onboarding.acceptConsent()

        assertTrue(OnboardingPreferences(context).hasAcceptedConsent)
    }

    private companion object {
        const val PREFERENCES_NAME = "echovault_private_preferences"
    }
}
