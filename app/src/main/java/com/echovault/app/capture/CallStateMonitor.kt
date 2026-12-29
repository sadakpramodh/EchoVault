@file:Suppress("DEPRECATION")

package com.echovault.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import androidx.annotation.RequiresApi

internal class CallStateMonitor(
    context: Context,
    private val onCallActiveChanged: (Boolean) -> Unit,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val telephonyManager = appContext.getSystemService(TelephonyManager::class.java)
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "echovault-call-state")
        }
    @RequiresApi(Build.VERSION_CODES.S)
    private var callback: TelephonyCallback? = null
    private var legacyListener: PhoneStateListener? = null
    private var legacyHandlerThread: HandlerThread? = null
    private var registered = false

    fun start(): Boolean {
        if (appContext.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            executor.shutdown()
            return false
        }
        val manager = telephonyManager ?: run {
            executor.shutdown()
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            startWithTelephonyCallback(manager)
        } else {
            startWithPhoneStateListener(manager)
        }
        registered = true
        return true
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun startWithTelephonyCallback(manager: TelephonyManager) {
        val listener = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                onCallActiveChanged(state != TelephonyManager.CALL_STATE_IDLE)
            }
        }
        callback = listener
        manager.registerTelephonyCallback(executor, listener)
    }

    @Suppress("DEPRECATION")
    private fun startWithPhoneStateListener(manager: TelephonyManager) {
        val thread = HandlerThread("echovault-call-state-legacy").apply { start() }
        val ready = CountDownLatch(1)
        var startFailure: RuntimeException? = null
        val posted = Handler(thread.looper).post {
            try {
                val listener = object : PhoneStateListener() {
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        onCallActiveChanged(state != TelephonyManager.CALL_STATE_IDLE)
                    }
                }
                legacyListener = listener
                manager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            } catch (exception: RuntimeException) {
                startFailure = exception
            } finally {
                ready.countDown()
            }
        }
        if (!posted) {
            thread.quitSafely()
            throw IllegalStateException("Android could not start call-state monitoring.")
        }
        try {
            if (!ready.await(LEGACY_LISTENER_SETUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                thread.quitSafely()
                throw IllegalStateException("Android did not initialize call-state monitoring.")
            }
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
            thread.quitSafely()
            throw IllegalStateException("Call-state monitoring setup was interrupted.", exception)
        }
        startFailure?.let { exception ->
            thread.quitSafely()
            throw exception
        }
        legacyHandlerThread = thread
    }

    override fun close() {
        if (registered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            closeTelephonyCallback()
        } else if (registered) {
            closePhoneStateListener()
        }
        executor.shutdown()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun closeTelephonyCallback() {
        val manager = telephonyManager
        if (manager != null) {
            callback?.let(manager::unregisterTelephonyCallback)
            registered = false
            onCallActiveChanged(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun closePhoneStateListener() {
        val manager = telephonyManager
        val listener = legacyListener
        val thread = legacyHandlerThread
        try {
            if (manager != null && listener != null) {
                manager.listen(listener, PhoneStateListener.LISTEN_NONE)
            }
        } catch (_: SecurityException) {
            // Permission may have been revoked while capture was active.
        } finally {
            thread?.quitSafely()
            legacyHandlerThread = null
            legacyListener = null
            registered = false
            onCallActiveChanged(false)
        }
    }

    private companion object {
        const val LEGACY_LISTENER_SETUP_TIMEOUT_SECONDS = 5L
    }
}
