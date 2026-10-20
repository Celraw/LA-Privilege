package com.latools.privilege.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.latools.privilege.grant.GrantRecord
import com.latools.privilege.grant.GrantStore
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import kotlinx.coroutines.Dispatchers
import com.latools.privilege.server.CommandGuard
import com.latools.privilege.server.TrustedPackageStore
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

    /*
     * pingBinder() 本身就是一次 Binder 调用。应用列表要为几百个应用判定授权，
     * 原来每个应用探三次 —— 一次列表加载就是上千次 IPC。
     * 这里缓存 1 秒：同一批查询只探一次，状态也不会明显滞后。
     */
    @Volatile private var pingCachedAt = 0L
    @Volatile private var pingCachedValue = false

    /** 缓存版 [Shizuku.pingBinder]（1 秒 TTL）。 */
    fun shizukuRunningCached(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - pingCachedAt < 1_000L) return pingCachedValue
        pingCachedValue = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        pingCachedAt = now
        return pingCachedValue
    }

    /** 本地授权表判定（不碰 Shizuku），供批量场景使用。 */
    fun localGrantedFor(uid: Int, backend: PrivilegeBackend): Boolean =
        ::grants.isInitialized && grants.isGranted(uid, backend)

    fun localBlocked(uid: Int): Boolean = ::grants.isInitialized && grants.isBlocked(uid)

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
    /**
     * 执行一条命令 —— **所有第三方命令的唯一收口点**。
     *
     * ## 为什么命令拦截放在这里，而不是放在各个后端里
     *
     * 模块有两个执行后端，出口完全不同：
     *
     * ```
     * Dhizuku 后端 → Dhizuku.newProcess(...)        ← Dhizuku 协议，起 shell 进程
     * Shizuku 后端 → 模块自己的 PrivilegeShellService → ProcessBuilder("sh","-c",cmd)
     * ```
     *
     * 而 `CommandGuard` 原先只接在 **Shizuku 服务端的 `Service.newProcess()`** 上，
     * 那只覆盖"客户端直接调 Shizuku newProcess"这一条。结果是：
     *
     *   · Dhizuku 后端**完全绕开**它（走的是 Dhizuku 协议的 newProcess）；
     *   · 模块自己的 PrivilegeShellService 也绕开它（那是模块自己的 shell 服务）。
     *
     * 实测表现：测试应用调用模块接口执行 `am force-stop com.latools.app`，
     * 返回 `code=0`（执行成功），而守卫一条日志都没有。
     *
     * 所以拦截必须放在**命令进入后端之前**——也就是这里。它同时覆盖两个后端，
     * 而且不依赖"命令长什么样"（工具箱用 `/system/bin/am` 绝对路径，
     * 应用可能写 `am`，两者在这里都还是同一条字符串）。
     *
     * ## 为什么不会误拦工具箱自己的操作
     *
     * [CommandGuard] 只有在**同时**满足两个条件时才拦：
     *   1. 命令里出现受保护包名（模块自己 / 工具箱）；
     *   2. 命令含破坏性动词（force-stop / disable / uninstall / kill）。
     *
     * 工具箱强停的是病毒（目标是别的包名），条件 1 不成立 → 放行。
     * 只有"目标正好是工具箱或模块本身"才会被拦 —— 那正是要拦的事。
     */
    fun exec(command: String, backend: PrivilegeBackend): ShellResult {
        /*
         * 用 `arrayOf("sh", "-c", command)` 形式做检查：这是两个后端真实执行的
         * 形状，保证判定与执行看的是同一件事。Guard 内部会把参数拼成整串再匹配，
         * 所以前缀不影响包名/动词的识别。
         *
         * 拦截后返回**失败的 ShellResult**（而不是抛给调用方）：
         * 调用方是跨进程的第三方应用，它拿到的是 `code != 0` 加一条可读的错误 ——
         * 这正是"给执行者返回错误"，比让它看到一个笼统的 Binder 异常更清楚。
         * 用户侧的弹窗由 CommandGuard 内部触发。
         */
        val blocked = runCatching { CommandGuard.check(arrayOf("sh", "-c", command)) }
            .exceptionOrNull()

        if (blocked != null) {
            Log.w(TAG, "exec blocked for backend=$backend: ${blocked.message} cmd=${command.take(200)}")
            return ShellResult.failure(blocked.message ?: "命令被拦截")
        }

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
    /**
     * @param checkShizukuFlags 传 false 时只用本地授权表判定。
     *   批量加载应用列表时，对「没有声明 Shizuku 权限、也不在本地授权表」的应用
     *   没必要去问 Shizuku —— 它不可能被授权，问了只是多一次 IPC。
     */
    fun isGrantedFor(
        uid: Int,
        backend: PrivilegeBackend,
        checkShizukuFlags: Boolean = true,
    ): Boolean {
        if (!::grants.isInitialized) return false
        if (checkShizukuFlags &&
            backend == PrivilegeBackend.SHIZUKU &&
            shizukuRunningCached()
        ) {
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
        val shizukuBlocked = if (shizukuRunningCached()) {
            runCatching {
                Shizuku.getFlagsForUid(uid, ConfigManager.MASK_PERMISSION) and
                    ConfigManager.FLAG_DENIED != 0
            }.getOrDefault(false)
        } else false
        return shizukuBlocked || grants.isBlocked(uid)
    }

    fun grantApp(uid: Int, packageName: String, label: String, backend: PrivilegeBackend): Boolean {
        if (backend == PrivilegeBackend.SHIZUKU) {
            /*
             * 同步给 Shizuku 服务端。
             *
             * ⚠️ 这里**故意不把异常当失败**，原因有两层：
             *
             * 1. 服务端在授权时会先写 configManager（权威记录）、再尽力授予运行时权限。
             *    不同签名的应用会在后者抛 SecurityException（见 AndroidManifest 里
             *    API_V23 的 signature 级别）—— 但**记录已经写进去了**，
             *    服务端侧的判定已经生效。此时报"失败"是不准确的。
             *
             * 2. 是否真的有特权，唯一可靠的判据是下面 grants.grant(...) 的结果
             *    以及服务端真正的 SignatureGuard 判定，不是这次 IPC 有没有抛异常。
             *
             * 所以异常只记日志；返回值交给本地记录决定。这样界面上
             * "授权成功/失败"与真实状态一致，而不是"其实授上了却报失败"。
             */
            runCatching {
                check(Shizuku.pingBinder()) { "Shizuku server is not connected" }
                Shizuku.updateFlagsForUid(
                    uid,
                    ConfigManager.MASK_PERMISSION,
                    ConfigManager.FLAG_ALLOWED,
                )
            }.onFailure {
                Log.w(TAG, "Cannot sync Shizuku permission for uid $uid (server-side record may still stand)", it)
            }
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
        // 本地记录已经写成功，所以下面这段是"尽力同步给 Shizuku 服务端"，
        // **不应该**因为它失败而把整个操作判为失败 —— 否则界面会报
        // "更新 App Profile 失败"，而用户其实看到的是本地状态已经改了，
        // 两边不一致比直接报错更难排查。
        //
        // 服务端现在也会吞掉签名不匹配的权限异常（见 ShizukuService.updateFlagsForUid），
        // 这里再兜一层是为了老版本服务端仍然装着的情况。
        runCatching {
            if (Shizuku.pingBinder()) {
                Shizuku.updateFlagsForUid(
                    uid,
                    ConfigManager.MASK_PERMISSION,
                    if (blocked) ConfigManager.FLAG_DENIED else 0,
                )
            }
        }.onFailure {
            Log.w(TAG, "Cannot update Shizuku block state for uid $uid (local record kept)", it)
        }
        _grantRevision.value++
        return true
    }

    fun revokeAllFor(uid: Int) {
        revokeApp(uid, PrivilegeBackend.SHIZUKU)
        revokeApp(uid, PrivilegeBackend.DHIZUKU)
    }

    /**
     * 切换某个应用的「完全信任此软件」。
     *
     * ## 这个开关解锁两件事
     *
     * 1. **自建 shell 用户服务** —— 判定在服务端 `SignatureGuard.checkUserServiceCaller()`；
     * 2. **命令免检** —— 模块不再对它的命令做任何拦截（判定在 [com.latools.privilege.server.CommandGuard]）。
     *
     * 第 2 条是后来补上的：此前"完全信任"只管第 1 条，于是出现了一个自相矛盾的
     * 状态 —— 应用被用户标记为完全信任、却仍然被模块以"篡改安全设置"为由拒绝命令
     * （真机故障：工具箱开自己的无障碍服务被自己人拦下）。
     * 现在两者统一：**完全信任 = 不做任何拦截**，名副其实。
     *
     * ## 为什么必须主动推送
     *
     * 命令拦截跑在**服务端进程**（uid 2000），它读不到本进程的 [GrantStore]。
     * 所以每次切换都要把最新名单推过去（见 [TrustedPackageStore]）。
     * 不能只写本地存储就完事 —— 那样界面显示"已信任"，命令却照样被拦。
     *
     * @return false 表示该应用还没有授权记录 —— 不允许凭空信任一个未授权的应用
     */
    fun setAppTrusted(uid: Int, trusted: Boolean): Boolean {
        if (!::grants.isInitialized) return false
        val ok = runCatching { grants.setTrusted(uid, trusted) }.getOrDefault(false)
        if (!ok) {
            Log.w(TAG, "setAppTrusted uid=$uid failed (no grant record?)")
            return false
        }
        _grantRevision.value++
        Log.i(TAG, "setAppTrusted uid=$uid trusted=$trusted")
        // 推送给本进程与服务端两处：
        //   · 本进程：模块应用进程也有一个 CommandGuard 实例（PrivilegeService.guardCommand 用）；
        //   · 服务端：uid 2000 的进程读不到本进程内存，必须落共享文件（见 TrustedPackageStore）。
        //
        // 原先这里只做了前者，注释还写着"服务端那份由其它地方负责" —— 但**没有任何地方负责**，
        // 于是用户点了「完全信任」却照样被服务端拦截。这是真机报过来的故障。
        val trusted = runCatching {
            grants.all().filter { it.trusted }
                .map { it.packageName }
                .filter { it.isNotBlank() }
                .toSet()
        }.getOrDefault(emptySet())
        runCatching { CommandGuard.installTrusted(trusted) }
            .onFailure { Log.w(TAG, "cannot push trusted packages to local guard", it) }
        runCatching { TrustedPackageStore.publishForServer(trusted) }
            .onFailure { Log.w(TAG, "cannot publish trusted packages to server", it) }
        return true
    }

    /** 该应用是否被用户标记为「完全信任」。供 UI 与诊断使用。 */
    fun isAppTrusted(uid: Int): Boolean =
        if (::grants.isInitialized) runCatching { grants.isTrusted(uid) }.getOrDefault(false) else false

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