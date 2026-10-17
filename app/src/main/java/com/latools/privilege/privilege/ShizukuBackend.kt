package com.latools.privilege.privilege

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.latools.privilege.BuildConfig
import com.latools.privilege.IPrivilegeShell
import com.latools.privilege.shell.PrivilegeShellService
import rikka.shizuku.Shizuku

/**
 * Shizuku backend.
 *
 * Shizuku hands out a binder from a process started over ADB (or root). The
 * modern, supported way for an app to run its *own* code with that identity is
 * a user service, so we bind [PrivilegeShellService] and route every command
 * through it. No `su`, no kernel module, no root required.
 */
class ShizukuBackend(private val context: Context) {

    @Volatile
    private var shell: IPrivilegeShell? = null

    @Volatile
    private var binding = false

    @Volatile
    var lastError: String? = null
        private set

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, PrivilegeShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("privileged")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shell = IPrivilegeShell.Stub.asInterface(service)
            binding = false
            lastError = null
            Log.i(TAG, "privileged shell service connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shell = null
            binding = false
            Log.w(TAG, "privileged shell service disconnected")
        }
    }

    /** The Shizuku app itself is installed. */
    val installed: Boolean
        get() = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)

    /** Shizuku's binder is alive, i.e. the service was started. */
    val running: Boolean
        get() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** This app holds the Shizuku runtime permission. */
    val granted: Boolean
        get() = runCatching {
            running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    /** uid the Shizuku service runs as, or -1 when unknown. */
    val uid: Int
        get() = runCatching { if (running) Shizuku.getUid() else -1 }.getOrDefault(-1)

    val versionName: String?
        get() = runCatching { if (running) "Shizuku ${Shizuku.getVersion()}" else null }.getOrNull()

    fun requestPermission(requestCode: Int) {
        runCatching { Shizuku.requestPermission(requestCode) }
            .onFailure {
                lastError = it.message
                Log.w(TAG, "requestPermission failed", it)
            }
    }

    fun shouldShowRationale(): Boolean =
        runCatching { running && Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    /** Bind the user service; safe to call repeatedly. */
    fun ensureBound() {
        if (shell != null || binding) return
        if (!running || !granted) return
        binding = true
        runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
            .onFailure {
                binding = false
                lastError = it.message
                Log.w(TAG, "bindUserService failed", it)
            }
    }

    fun unbind() {
        // Ask the user service to exit itself, then drop our connection.
        // remove = false keeps the process alive; the service kills itself.
        runCatching { shell?.destroy() }
        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, false) }
        shell = null
        binding = false
    }

    /** Run a command with shell identity and return `[code, stdout, stderr]`. */
    fun exec(command: String): ShellResult {
        ensureBound()
        val service = shell
            ?: return ShellResult.failure(
                when {
                    !installed -> "未检测到 Shizuku"
                    !running -> "Shizuku 未运行，请先启动 Shizuku"
                    !granted -> "尚未获得 Shizuku 授权"
                    else -> "Shizuku 服务未连接"
                }
            )
        return runCatching { ShellResult.fromTriple(service.exec(command)) }
            .getOrElse {
                Log.w(TAG, "exec failed: $command", it)
                ShellResult.failure(it.message ?: "Shizuku 执行失败")
            }
    }

    // ---- privileged file access -------------------------------------------

    fun writeFile(path: String, data: ByteArray, append: Boolean): Boolean {
        val service = shell ?: return false
        return runCatching { service.writeFile(path, data, append); true }.getOrDefault(false)
    }

    fun makeDirectory(path: String): Boolean {
        val service = shell ?: return false
        return runCatching { service.makeDirectory(path); true }.getOrDefault(false)
    }

    fun removePath(path: String): Boolean {
        val service = shell ?: return false
        return runCatching { service.removePath(path); true }.getOrDefault(false)
    }

    fun readFile(path: String): String? {
        val service = shell ?: return null
        return runCatching { service.readFile(path) }.getOrNull()
    }

    private companion object {
        const val TAG = "ShizukuBackend"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
