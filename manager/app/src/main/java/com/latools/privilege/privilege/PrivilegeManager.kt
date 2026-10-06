package com.latools.privilege.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import android.util.Log
import com.latools.privilege.grant.GrantRecord
import com.latools.privilege.grant.GrantStore
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ConfigManager

/**
 * The heart of the module: it owns both privilege backends, decides which one
 * is active, executes commands on their behalf and tracks which other apps are
 * allowed to borrow that privilege.
 *
 * There is deliberately no root path anywhere in here.
 */
object PrivilegeManager {

    /** Bump when the exported AIDL contract changes. */
    const val API_VERSION = 2

    const val REQUEST_CODE_SHIZUKU = 4201
    const val REQUEST_CODE_DHIZUKU = 4202

    private const val TAG = "PrivilegeManager"
    private const val PREFS = "latools_privilege_settings"
    private const val KEY_PREFERRED = "preferred_backend"

    private var appContext: Context? = null
    private var shizukuBackend: ShizukuBackend? = null
    private var dhizukuBackend: DhizukuBackend? = null
    private var keepAliveRunning = false

    lateinit var grants: GrantStore
        private set

    private val _status = MutableStateFlow(PrivilegeStatus())
    val status: StateFlow<PrivilegeStatus> = _status.asStateFlow()

    private val _preferred = MutableStateFlow(PrivilegeBackend.SHIZUKU)
    val preferred: StateFlow<PrivilegeBackend> = _preferred.asStateFlow()

    /** Incremented every time the grant list changes, so UI can recompose. */
    private val _grantRevision = MutableStateFlow(0)
    val grantRevision: StateFlow<Int> = _grantRevision.asStateFlow()

    val initialized: Boolean get() = appContext != null

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        grants = GrantStore(app)
        shizukuBackend = ShizukuBackend(app)
        dhizukuBackend = DhizukuBackend(app)
        val stored = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED, null)
        _preferred.value = PrivilegeBackend.fromId(stored).takeIf { it != PrivilegeBackend.NONE }
            ?: PrivilegeBackend.SHIZUKU
        refresh()
    }

    /** Re-read both backends and recompute the active one. */
    fun refresh(): PrivilegeStatus {
        val shizuku = shizukuBackend
        val dhizuku = dhizukuBackend
        val context = appContext
        if (shizuku == null || dhizuku == null || context == null) return _status.value

        val shizukuInstalled = shizuku.installed
        val shizukuRunning = shizuku.running
        val shizukuGranted = shizuku.granted
        val dhizukuAvailable = dhizuku.available
        val dhizukuGranted = dhizuku.granted

        val active = when {
            shizukuGranted && _preferred.value != PrivilegeBackend.DHIZUKU -> PrivilegeBackend.SHIZUKU
            dhizukuGranted && _preferred.value == PrivilegeBackend.DHIZUKU -> PrivilegeBackend.DHIZUKU
            shizukuGranted -> PrivilegeBackend.SHIZUKU
            dhizukuGranted -> PrivilegeBackend.DHIZUKU
            else -> PrivilegeBackend.NONE
        }

        val uid = when (active) {
            PrivilegeBackend.SHIZUKU -> shizuku.uid
            PrivilegeBackend.DHIZUKU -> dhizuku.ownerUid
            PrivilegeBackend.NONE -> -1
        }

        val status = PrivilegeStatus(
            activeBackend = active,
            shizukuInstalled = shizukuInstalled,
            shizukuRunning = shizukuRunning,
            shizukuGranted = shizukuGranted,
            dhizukuAvailable = dhizukuAvailable,
            dhizukuGranted = dhizukuGranted,
            uid = uid,
            backendVersion = when (active) {
                PrivilegeBackend.SHIZUKU -> shizuku.versionName
                PrivilegeBackend.DHIZUKU -> dhizuku.versionName
                PrivilegeBackend.NONE -> null
            },
            lastError = shizuku.lastError ?: dhizuku.lastError,
        )
        _status.value = status
        syncKeepAlive(status.connected)
        return status
    }

    /**
     * Keep the process out of the OEM freezer while a backend is usable.
     *
     * MIUI and friends freeze backgrounded apps, and a frozen process cannot
     * answer the exported privilege service: a request from another app would
     * bind "successfully" and then never arrive. A foreground service is the
     * supported way to stay exempt.
     */
    private fun syncKeepAlive(connected: Boolean) {
        val context = appContext ?: return
        if (connected == keepAliveRunning) return
        keepAliveRunning = connected
        if (connected) {
            PrivilegeKeepAliveService.start(context)
        } else {
            PrivilegeKeepAliveService.stop(context)
        }
    }

    /** Switch the preferred backend and persist the choice. */
    fun setPreferredBackend(backend: PrivilegeBackend) {
        _preferred.value = backend
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_PREFERRED, backend.id)?.apply()
        refresh()
    }

    /**
     * Ask the active backend for permission. Returns true when a request was
     * actually dispatched (or permission was already held).
     */
    fun requestPermission(): Boolean {
        return when (_preferred.value) {
            PrivilegeBackend.DHIZUKU -> {
                val backend = dhizukuBackend ?: return false
                if (backend.granted) return true
                backend.requestPermission(object : DhizukuRequestPermissionListener() {
                    override fun onRequestPermission(grantResult: Int) {
                        Log.i(TAG, "dhizuku permission result: $grantResult")
                        refresh()
                    }
                })
                true
            }

            else -> {
                val backend = shizukuBackend ?: return false
                if (backend.granted) {
                    backend.ensureBound()
                    return true
                }
                if (!backend.running) return false
                backend.requestPermission(REQUEST_CODE_SHIZUKU)
                true
            }
        }
    }

    /** Called from the Shizuku permission result listener. */
    fun onShizukuPermissionResult(granted: Boolean) {
        Log.i(TAG, "shizuku permission result: $granted")
        shizukuBackend?.ensureBound()
        refresh()
    }

    /** Execute a command with the active backend (blocking). */
    fun exec(command: String): ShellResult {
        refresh()
        return exec(command, _status.value.activeBackend)
    }

    /** Execute with exactly [backend]; never fall through to a different identity. */
    fun exec(command: String, backend: PrivilegeBackend): ShellResult {
        return when (backend) {
            PrivilegeBackend.SHIZUKU -> shizukuBackend?.exec(command)
                ?: ShellResult.failure("Shizuku 后端未初始化")

            PrivilegeBackend.DHIZUKU -> dhizukuBackend?.takeIf { it.granted }?.exec(command)
                ?: ShellResult.failure("尚未获得 Dhizuku 授权")

            PrivilegeBackend.NONE -> ShellResult.failure(
                when {
                    !_status.value.shizukuInstalled && !_status.value.dhizukuAvailable ->
                        "未检测到 Shizuku 或 Dhizuku"

                    else -> "请先在首页连接 ${_preferred.value.displayName} 并完成授权"
                }
            )
        }
    }

    suspend fun run(command: String): ShellResult = withContext(Dispatchers.IO) { exec(command) }

    /** Convenience: run and return stdout only, empty on failure. */
    suspend fun runText(command: String): String = run(command).stdoutText

    // ---- privileged file access -------------------------------------------
    //
    // Shizuku can push bytes straight into the shell process through the user
    // service. Dhizuku has no such channel, so there we tunnel the bytes
    // through base64 shell commands instead.

    fun writeFile(path: String, data: ByteArray, append: Boolean = false): Boolean {
        return when (_status.value.activeBackend) {
            PrivilegeBackend.SHIZUKU -> shizukuBackend?.writeFile(path, data, append) ?: false
            PrivilegeBackend.DHIZUKU -> writeFileViaShell(path, data, append)
            PrivilegeBackend.NONE -> false
        }
    }

    fun makeDirectory(path: String): Boolean {
        return when (_status.value.activeBackend) {
            PrivilegeBackend.SHIZUKU -> shizukuBackend?.makeDirectory(path) ?: false
            PrivilegeBackend.DHIZUKU -> exec("mkdir -p '$path'").isSuccess
            PrivilegeBackend.NONE -> false
        }
    }

    fun removePath(path: String): Boolean {
        return when (_status.value.activeBackend) {
            PrivilegeBackend.SHIZUKU -> shizukuBackend?.removePath(path) ?: false
            PrivilegeBackend.DHIZUKU -> exec("rm -rf '$path'").isSuccess
            PrivilegeBackend.NONE -> false
        }
    }

    fun readFile(path: String): String? {
        return when (_status.value.activeBackend) {
            PrivilegeBackend.SHIZUKU -> shizukuBackend?.readFile(path)
            PrivilegeBackend.DHIZUKU -> exec("cat '$path'").takeIf { it.isSuccess }?.stdoutText
            PrivilegeBackend.NONE -> null
        }
    }

    fun fileExists(path: String): Boolean = exec("test -e '$path' && echo yes").stdoutText.trim() == "yes"

    private fun writeFileViaShell(path: String, data: ByteArray, append: Boolean): Boolean {
        val parent = path.substringBeforeLast('/', "")
        val prepare = buildString {
            if (parent.isNotEmpty()) append("mkdir -p '$parent' && ")
        }

        if (data.isEmpty()) {
            val op = if (append) ">>" else ">"
            return exec("$prepare: $op '$path'").isSuccess
        }

        var offset = 0
        var first = true
        while (offset < data.size) {
            val end = minOf(offset + BASE64_CHUNK, data.size)
            val encoded = Base64.encodeToString(data.copyOfRange(offset, end), Base64.NO_WRAP)
            val redirect = if (first && !append) ">" else ">>"
            val ok = exec("printf %s '$encoded' | base64 -d $redirect '$path'").isSuccess
            if (!ok) return false
            first = false
            offset = end
        }
        return true
    }

    fun unbind() {
        shizukuBackend?.unbind()
    }

    // ---- grant bookkeeping -------------------------------------------------

    fun grantedApps(): List<GrantRecord> = if (::grants.isInitialized) grants.all() else emptyList()

    /** Count real backend grants, not merely rows cached in [GrantStore]. */
    fun grantedAppCount(): Int {
        val context = appContext ?: return 0
        val packages = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getInstalledPackages(
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            }
        }.getOrDefault(emptyList())
        return packages.asSequence()
            .filter { it.packageName != context.packageName }
            .filter { PrivilegeBackend.declaredBy(it.requestedPermissions?.toList()).isNotEmpty() }
            .mapNotNull { it.applicationInfo?.uid }
            .distinct()
            .count(::isGrantedFor)
    }

    /** True when [uid] may borrow [backend]. */
    fun isGrantedFor(uid: Int, backend: PrivilegeBackend): Boolean {
        if (!::grants.isInitialized) return false
        if (backend == PrivilegeBackend.SHIZUKU && runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return runCatching {
                Shizuku.getFlagsForUid(uid, ConfigManager.MASK_PERMISSION) and
                    ConfigManager.FLAG_ALLOWED != 0
            }.getOrElse {
                Log.w(TAG, "Cannot read Shizuku permission flags for uid $uid", it)
                grants.isGranted(uid, backend)
            }
        }
        return grants.isGranted(uid, backend)
    }

    /** True when [uid]'s current package identity may borrow anything at all. */
    fun isGrantedFor(uid: Int): Boolean =
        isGrantedFor(uid, PrivilegeBackend.SHIZUKU) ||
            isGrantedFor(uid, PrivilegeBackend.DHIZUKU)

    fun isBlocked(uid: Int): Boolean {
        if (!::grants.isInitialized) return false
        val shizukuBlocked = if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            runCatching {
                Shizuku.getFlagsForUid(uid, ConfigManager.MASK_PERMISSION) and
                    ConfigManager.FLAG_DENIED != 0
            }.getOrDefault(false)
        } else false
        return shizukuBlocked || grants.isBlocked(uid)
    }

    fun grantApp(uid: Int, packageName: String, label: String, backend: PrivilegeBackend): Boolean {
        if (backend == PrivilegeBackend.SHIZUKU) {
            val updated = runCatching {
                check(Shizuku.pingBinder()) { "Shizuku server is not connected" }
                Shizuku.updateFlagsForUid(
                    uid,
                    ConfigManager.MASK_PERMISSION,
                    ConfigManager.FLAG_ALLOWED,
                )
                true
            }.getOrElse {
                Log.w(TAG, "Cannot grant real Shizuku permission for uid $uid", it)
                false
            }
            if (!updated) return false
        }
        val granted = grants.grant(uid, packageName, label, backend)
        if (granted) _grantRevision.value++
        return granted
    }

    fun revokeApp(uid: Int, backend: PrivilegeBackend) {
        if (backend == PrivilegeBackend.SHIZUKU) {
            runCatching {
                if (Shizuku.pingBinder()) {
                    Shizuku.updateFlagsForUid(
                        uid,
                        ConfigManager.MASK_PERMISSION,
                        0,
                    )
                }
            }.onFailure { Log.w(TAG, "Cannot revoke real Shizuku permission for uid $uid", it) }
        }
        grants.revoke(uid, backend)
        _grantRevision.value++
    }

    fun setBlocked(uid: Int, packageName: String, label: String, blocked: Boolean): Boolean {
        val local = grants.setBlocked(uid, packageName, label, blocked)
        if (!local) return false
        runCatching {
            if (Shizuku.pingBinder()) {
                Shizuku.updateFlagsForUid(
                    uid,
                    ConfigManager.MASK_PERMISSION,
                    if (blocked) ConfigManager.FLAG_DENIED else 0,
                )
            }
        }.onFailure {
            Log.w(TAG, "Cannot update Shizuku block state for uid $uid", it)
            return false
        }
        _grantRevision.value++
        return true
    }

    fun revokeAllFor(uid: Int) {
        revokeApp(uid, PrivilegeBackend.SHIZUKU)
        revokeApp(uid, PrivilegeBackend.DHIZUKU)
    }

    fun touchApp(uid: Int) {
        runCatching { grants.touch(uid) }
    }

    /** Resolve `packageName to label` for an arbitrary uid. */
    fun describeUid(uid: Int): Pair<String, String> =
        if (::grants.isInitialized) grants.describe(uid) else "" to "uid $uid"

    /**
     * The backends [packageName] declares by requesting the matching API
     * permission. Only these can ever be granted to it.
     */
    fun declaredBackends(packageName: String): Set<PrivilegeBackend> {
        val context = appContext ?: return emptySet()
        if (packageName.isBlank()) return emptySet()
        val requested = runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            }
            info.requestedPermissions?.toList()
        }.getOrNull()
        return PrivilegeBackend.declaredBy(requested)
    }
}

/** Binder transactions cap out around 1 MB, so keep chunks comfortably below. */
private const val BASE64_CHUNK = 32 * 1024
