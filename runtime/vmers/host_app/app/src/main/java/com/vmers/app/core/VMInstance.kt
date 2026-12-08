package com.vmers.app.core

import android.content.Context
import com.vmers.app.debug.LogcatManager
import java.io.File

class VMInstance(
    val context: Context,
    val config: VMConfig
) {
    private val tag = "Vmers-Instance"
    val vmBaseDir = File(context.filesDir, "vm/${config.id}")
    val rootfsDir = File(vmBaseDir, "fs")
    val dataDir = File(rootfsDir, "data")
    val systemDir = File(rootfsDir, "system")

    @Volatile
    var isRunning: Boolean = false
        private set

    init {
        vmBaseDir.mkdirs()
        rootfsDir.mkdirs()
    }

    fun isInstalled(): Boolean =
        File(systemDir, "build.prop").isFile &&
        File(systemDir, "bin/app_process64").isFile &&
        File(systemDir, "bin/linker64").isFile

    fun getRuntimeDiagnostics(): String {
        if (!NativeEngine.isAvailable()) {
            return "Native engine library is not loaded. Rebuild the APK with the configured Android NDK."
        }
        return try {
            NativeEngine.getRuntimeDiagnostics(rootfsDir.absolutePath)
        } catch (e: Throwable) {
            "Runtime diagnostics unavailable: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Refuse to fake a successful Android boot when no complete backend exists. */
    @Synchronized
    fun startVM(): Boolean {
        if (isRunning) return true
        LogcatManager.logInfo(tag, "Running Android guest capability preflight for ${config.id}...")
        if (!isInstalled()) {
            LogcatManager.logError(tag, "ROM validation failed: build.prop, app_process64, or linker64 missing.")
            isRunning = false
            return false
        }
        LogcatManager.logEngineOutput(getRuntimeDiagnostics())
        isRunning = false
        LogcatManager.logWarn(tag, "Guest boot blocked: no complete Android VM backend is present.")
        return false
    }

    @Synchronized
    fun stopVM() {
        try {
            if (NativeEngine.isAvailable()) NativeEngine.stopContainerNative()
        } catch (e: Throwable) {
            LogcatManager.logWarn(tag, "Native stop: ${e.message}")
        }
        isRunning = false
    }
}
