package com.latools.privilege.privilege

import android.content.Context
import android.util.Log
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Dhizuku backend.
 *
 * Dhizuku exposes a device-owner (or profile-owner) identity to other apps.
 * Its binder can fork remote processes, which is exactly what we need to run
 * shell commands with that elevated, still non-root, identity.
 */
class DhizukuBackend(private val context: Context) {

    @Volatile
    private var initialized = false

    @Volatile
    var lastError: String? = null
        private set

    /** Acquire the Dhizuku binder. Returns false when Dhizuku is not set up. */
    fun ensureInit(): Boolean {
        if (initialized) return true
        val ok = runCatching { Dhizuku.init(context) }.getOrElse {
            lastError = it.message
            Log.w(TAG, "Dhizuku.init failed", it)
            false
        }
        initialized = ok
        return ok
    }

    /** A device owner speaking the Dhizuku protocol exists. */
    val available: Boolean
        get() = runCatching { ensureInit() }.getOrDefault(false)

    /** Dhizuku granted this app access to the privileged API. */
    val granted: Boolean
        get() = runCatching { available && Dhizuku.isPermissionGranted() }.getOrDefault(false)

    val versionName: String?
        get() = runCatching {
            if (available) "Dhizuku ${Dhizuku.getVersionName()}" else null
        }.getOrNull()

    /** uid of the device owner package that hosts the Dhizuku service. */
    val ownerUid: Int
        get() = runCatching {
            if (!ensureInit()) return@runCatching -1
            context.packageManager.getApplicationInfo(Dhizuku.getOwnerPackageName(), 0).uid
        }.getOrDefault(-1)

    fun requestPermission(listener: DhizukuRequestPermissionListener) {
        if (!ensureInit()) {
            lastError = "Dhizuku 不可用"
            return
        }
        runCatching { Dhizuku.requestPermission(listener) }
            .onFailure {
                lastError = it.message
                Log.w(TAG, "requestPermission failed", it)
            }
    }

    /** Run a command as the device owner and return `[code, stdout, stderr]`. */
    fun exec(command: String): ShellResult {
        if (!ensureInit()) return ShellResult.failure("未检测到可用的 Dhizuku 设备所有者")
        if (!granted) return ShellResult.failure("尚未获得 Dhizuku 授权")

        return runCatching {
            val process = Dhizuku.newProcess(arrayOf(SHELL, "-c", command), null, null)
            // Drain both pipes concurrently. Reading either stream to EOF first
            // can deadlock when the child fills the other pipe's buffer.
            val stdout = CompletableFuture.supplyAsync {
                process.inputStream.bufferedReader().use { it.readText() }
            }
            val stderr = CompletableFuture.supplyAsync {
                process.errorStream.bufferedReader().use { it.readText() }
            }

            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                stdout.cancel(true)
                stderr.cancel(true)
                return@runCatching ShellResult.failure("Dhizuku 命令执行超时")
            }
            ShellResult(
                process.exitValue(),
                stdout.get(STREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS).toOutputLines(),
                stderr.get(STREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS).toOutputLines(),
            )
        }.getOrElse {
            Log.w(TAG, "exec failed: $command", it)
            ShellResult.failure(it.message ?: "Dhizuku 执行失败")
        }
    }

    private companion object {
        const val TAG = "DhizukuBackend"
        const val SHELL = "sh"
        const val TIMEOUT_SECONDS = 60L
        const val STREAM_TIMEOUT_SECONDS = 5L

        fun String.toOutputLines(): List<String> = if (isEmpty()) emptyList() else lines()
    }
}
