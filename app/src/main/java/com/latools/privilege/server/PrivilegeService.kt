package com.latools.privilege.server

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import com.latools.privilege.IPrivilegeCallback
import com.latools.privilege.IPrivilegeService
import com.latools.privilege.grant.PendingGrantRequests
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.ShellResult
import com.latools.privilege.ui.grantrequest.GrantRequestActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The exported half of the module: other applications bind here to borrow the
 * privilege this app holds through Shizuku or Dhizuku.
 *
 * Requested by design, every call is checked against the user managed grant
 * list keyed by the caller's uid, so an app can never silently gain access.
 * Grants are per backend: an app that only declares Dhizuku can never be handed
 * Shizuku, and vice versa.
 */
class PrivilegeService : Service() {

    /** uid -> 上次弹授权页时间（限流）。 */
    private val lastPromptAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val binder = object : IPrivilegeService.Stub() {

        override fun getApiVersion(): Int = PrivilegeManager.API_VERSION

        // Report the cached status: refreshing here would probe both backends on
        // the caller's thread, which can block for seconds while Dhizuku binds.
        override fun getBackendName(): String =
            PrivilegeManager.status.value.activeBackend.displayName

        override fun isGranted(): Boolean = authorizedBackend(Binder.getCallingUid()) != null

        override fun requestGrant(callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            val (packageName, label) = PrivilegeManager.describeUid(uid)
            val declared = PrivilegeManager.declaredBackends(packageName)

            if (declared.isEmpty()) {
                // The caller does not declare any privilege API, so there is
                // nothing it could legitimately be granted.
                Log.i(TAG, "requestGrant uid=$uid declares no privilege API")
                runCatching { callback.onGrantResult(false) }
                return
            }

            if (PrivilegeManager.isBlocked(uid)) {
                Log.i(TAG, "requestGrant uid=$uid is explicitly blocked")
                runCatching { callback.onGrantResult(false) }
                return
            }

            if (declared.all { PrivilegeManager.isGrantedFor(uid, it) }) {
                Log.i(TAG, "requestGrant uid=$uid already granted")
                runCatching { callback.onGrantResult(true) }
                return
            }

            // 限流：同一 uid 10 秒内最多弹一次授权页，防止被反复拉起骚扰/钓鱼
            val now = System.currentTimeMillis()
            val last = lastPromptAt[uid] ?: 0L
            if (now - last < 10_000L) {
                Log.i(TAG, "requestGrant uid=$uid rate-limited")
                runCatching { callback.onGrantResult(false) }
                return
            }
            lastPromptAt[uid] = now

            PendingGrantRequests.add(uid, packageName, label, declared, callback)
            Log.i(
                TAG,
                "requestGrant uid=$uid pkg=$packageName " +
                    "backends=${declared.joinToString { it.id }} " +
                    "queued=${PendingGrantRequests.requests.value.size}",
            )
            promptUser(label)
        }

        override fun getGrantIntent(): Intent {
            val request = PendingGrantRequests.peek(Binder.getCallingUid()) ?: return Intent()
            return GrantRequestActivity.createIntent(
                this@PrivilegeService,
                request.uid,
                request.launchToken,
                callerTaskId = findCallerTaskId(),
            )
        }

        /**
         * 找出"调用方所在的任务"，用于弹窗关闭后把用户送回去。
         *
         * ## 为什么需要这个
         *
         * 弹窗 Activity 有 `singleInstance` + `taskAffinity=""`，而这里是
         * **Service 上下文**启动它（必须带 `FLAG_ACTIVITY_NEW_TASK`），
         * 于是弹窗跑在自己独立的任务里。用户点「拒绝」后弹窗任务变空，
         * 系统找不回下面那个应用 —— 实测现象就是**直接退回桌面**。
         *
         * ## 为什么用"最近任务里第一个不是自己的"
         *
         * 客户端是在**前台**发起这个调用的（README 里的契约：requestGrant 后
         * 立刻 startActivity），所以调用方的任务必然是最近使用过的那个。
         * 排除本模块自己的任务，剩下的第一个就是它。
         *
         * 拿不到就返回 -1，弹窗那边会退化成原行为（回桌面），
         * 而不是乱跳到某个无关应用 —— 猜错任务比不跳更糟。
         */
        private fun findCallerTaskId(): Int = runCatching {
            val am = getSystemService(android.app.ActivityManager::class.java)
                ?: return@runCatching -1
            val ownPackage = applicationContext.packageName
            @Suppress("DEPRECATION")
            val tasks = am.getRunningTasks(12).orEmpty()
            tasks.firstOrNull { it?.topActivity?.packageName != ownPackage }
                ?.id ?: -1
        }.getOrDefault(-1)

        override fun exec(command: String): Array<String> {
            val uid = Binder.getCallingUid()
            val backend = authorizedBackend(uid)
            if (backend == null) {
                // 未授权的尝试同样入审计：排查"谁在用我们的特权"时，
                // 被拒的那几条往往比放行的更有价值。
                CommandAudit.record("aidl-sync", uid, packageOf(uid), command, "DENY(not granted)")
                return ShellResult.toTriple(
                    ShellResult.failure("com.latools.privilege: this app is not granted", code = -13)
                )
            }
            /*
             * ⚠️ 命令拦截必须在这里也要做一次。
             *
             * ## 为什么服务端那份拦不住这条路径
             *
             * `CommandGuard` 原先只接在 Shizuku 服务端的 `Service.newProcess()` 上。
             * 但本方法走的是**模块自己的执行后端**：
             *
             *   PrivilegeShellService → ProcessBuilder("sh", "-c", command)
             *   DhizukuBackend        → Dhizuku.newProcess(...)  ← 这条经过服务端，会被拦
             *
             * 也就是说 Shizuku 后端这条**完全绕过了**服务端的命令拦截。
             * 这是实测发现的：测试应用调用本接口执行
             * `am force-stop com.latools.app`，命令成功执行，而守卫一条日志都没有。
             *
             * 模块作为"权限提供者"，所有第三方命令都会汇集到本方法 ——
             * 它才是最容易审计、也最该设防的那个点。
             */
            guardCommand(uid, command)
            PrivilegeManager.touchApp(uid)
            val result = PrivilegeManager.exec(command, backend)
            CommandAudit.record("aidl-sync", uid, packageOf(uid), command, "code=${result.code}")
            return ShellResult.toTriple(result)
        }

        override fun execAsync(command: String, callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            val backend = authorizedBackend(uid)
            if (backend == null) {
                CommandAudit.record("aidl-async", uid, packageOf(uid), command, "DENY(not granted)")
                runCatching { callback.onResult(-13, "", "com.latools.privilege: this app is not granted") }
                return
            }
            guardCommand(uid, command)
            PrivilegeManager.touchApp(uid)
            val packageName = packageOf(uid)
            scope.launch {
                val result = PrivilegeManager.exec(command, backend)
                CommandAudit.record("aidl-async", uid, packageName, command, "code=${result.code}")
                runCatching { callback.onResult(result.code, result.stdoutText, result.stderrText) }
            }
        }
    }

    /**
     * 对第三方通过 [IPrivilegeService] 提交的命令做拦截。
     *
     * ## 为什么用 `arrayOf("sh", "-c", command)` 做参数
     *
     * 这是两个执行后端真实使用的形式（见 `PrivilegeShellService` 与
     * `DhizukuBackend`，都是 `ProcessBuilder("sh", "-c", command)`）。
     * [CommandGuard.check] 会把参数用空格拼起来再判断，所以这里传什么形式
     * 只影响日志可读性 —— 但**必须与真实执行形式一致**，否则将来守卫若改成
     * 按参数位判断，两处就会脱节。
     *
     * ## 为什么抛异常（而不是在这里返回失败的 ShellResult）
     *
     * 调用点有两处（同步 [IPrivilegeService.Stub.exec] 与异步
     * [IPrivilegeService.Stub.execAsync]），返回值形状不同；抛异常让两处
     * 共用同一段判定。跨 Binder 传回客户端时它会变成 SecurityException，
     * 客户端据此知道"被防护拦下了"，而不是"模块坏了"。
     *
     * 弹窗由 [CommandGuard] 内部触发（它顺带做调用方归因），这里不重复发。
     */
    /**
     * 由 uid 反查包名（审计用）。拿不到就返回 null —— 审计里如实写 `-`，
     * 不编一个包名出来。
     */
    private fun packageOf(uid: Int): String? = runCatching {
        packageManager.getPackagesForUid(uid)?.firstOrNull()
    }.getOrNull()

    private fun guardCommand(uid: Int, command: String) {
        try {
            /*
             * 显式把调用方 uid 传进去，而不是让守卫自己去取 `Binder.getCallingUid()`。
             *
             * 同步 `exec` 那条路两者等价；但 `execAsync` 会把执行搬到协程里，
             * 那时线程上已经没有 Binder 事务，守卫再取只会拿到"我们自己"——
             * 于是"自己人豁免"会把攻击者当成家族成员放行。
             */
            CommandGuard.check(arrayOf("sh", "-c", command), uid)
        } catch (error: SecurityException) {
            Log.w(TAG, "exec blocked for uid=$uid: ${error.message} cmd=${command.take(200)}")
            throw error
        }
    }

    /**
     * Return the exact backend this caller may use. The returned value is also
     * passed to execution, preventing a backend switch between check and use.
     */
    private fun authorizedBackend(uid: Int): PrivilegeBackend? {
        val backend = PrivilegeManager.refresh().activeBackend
        return BackendAuthorization.select(backend) {
            PrivilegeManager.isGrantedFor(uid, it)
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "Privilege service bound")
        return binder
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Raise the authorization prompt.
     *
     * Always through the overlay activity, which draws the sheet on top of
     * whatever is already on screen. The hub is never navigated: pulling the
     * user into our main page would tear them out of the app they were using,
     * and that is not what an authorization prompt should do.
     *
     * The privileged start is what makes this work from the background - the
     * requesting app is in the foreground, so we are not - and it is exactly
     * how Shizuku raises its own permission prompt. A plain start, then a
     * notification, are the fallbacks for when no backend is active yet.
     */
    private fun promptUser(label: String) {
        if (startOverlayThroughPrivilege()) return

        // API v2 clients start getGrantIntent() from their foreground process.
        // Keep this notification for older clients that cannot do that yet.
        GrantRequestNotifier.notify(this, label)
    }

    /**
     * Launch the overlay as the shell user or the device owner. Their activity
     * starts are not subject to the background restriction that applies to us.
     */
    private fun startOverlayThroughPrivilege(): Boolean = runCatching {
        val request = PendingGrantRequests.requests.value.firstOrNull() ?: return false
        val component = ComponentName(this, GrantRequestActivity::class.java).flattenToShortString()
        PrivilegeManager.exec(
            "am start -a ${GrantRequestActivity.ACTION_REQUEST_PERMISSION} " +
                "--ei ${GrantRequestActivity.EXTRA_REQUEST_UID} ${request.uid} " +
                "--es ${GrantRequestActivity.EXTRA_LAUNCH_TOKEN} '${request.launchToken}' " +
                "-n $component"
        ).isSuccess
    }.getOrDefault(false)

    companion object {
        private const val TAG = "PrivilegeService"

        const val ACTION_BIND = "com.latools.privilege.action.PRIVILEGE_SERVICE"
    }
}
