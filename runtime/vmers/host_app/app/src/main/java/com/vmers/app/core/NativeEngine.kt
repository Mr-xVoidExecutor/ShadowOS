package com.vmers.app.core

import android.view.Surface

object NativeEngine {
    @Volatile private var libraryLoaded = false

    init {
        libraryLoaded = try {
            System.loadLibrary("vmers_jni")
            true
        } catch (e: UnsatisfiedLinkError) {
            e.printStackTrace()
            false
        }
    }

    fun isAvailable(): Boolean = libraryLoaded

    external fun initVMEnvironment(rootfsPath: String, width: Int, height: Int, dpi: Int): Boolean
    external fun getRuntimeDiagnostics(rootfsPath: String): String
    external fun startContainerNative(rootfsPath: String, width: Int, height: Int, dpi: Int, enableRoot: Boolean): Boolean
    external fun stopContainerNative()
    external fun setSurface(surface: Surface?)
    external fun sendTouchEvent(action: Int, x: Int, y: Int, pointerId: Int)
    external fun chmodRecursively(targetPath: String, mode: Int): Int
}
