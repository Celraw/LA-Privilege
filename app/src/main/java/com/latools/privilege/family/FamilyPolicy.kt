package com.latools.privilege.family

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.latools.privilege.grant.GrantStore
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ConfigManager

/**
 * 「同签名家族默认高权限」策略 —— **可关闭**。
 *
 * ## 语义
 *
 * 默认开启：所有与本模块同签名的应用（LA 工具箱等）**开箱即得**它们声明的那几个
 * 后端权限，不需要用户在授权列表里一个个点。用户可以关闭；关掉之后家族成员
 * 与普通第三方一视同仁，必须走「申请 → 本模块弹窗 → 用户同意」。
 *
 * ## 为什么要把策略"物化"成授权记录，而不是在判定时现算
 *
 * 判定发生在两个不同的进程里：
 *
 * ```
 * 应用进程（本类所在）      服务端进程（uid 2000，app_process）
 *   ├ 本模块 AIDL             └ 未修改的 Shizuku 客户端直接调这里的 binder
 *   └ Dhizuku 兼容层
 * ```
 *
 * 服务端**没有 Context**，读不到应用的 SharedPreferences（两者不是同一个 Linux uid），
 * 所以"家族默认高权限 + 开关状态"这份策略不能只存在应用私有存储里。
 * 这里的做法是把它**同步写进服务端自己的授权记录**（`Shizuku.updateFlagsForUid`）——
 * 服务端只认那份记录，于是：
 *
 *   · 服务端不需要读应用的存储，也就不需要新的跨进程通道；
 *   · 关掉开关时把记录撤回去，效果和"用户手动撤销"完全一样，口径唯一。
 *
 * 本地 [GrantStore] 同步写一份（带 `autoGranted` 标记），让本模块的授权列表、
 * Dhizuku 兼容层和 AIDL 通道看到同样的状态；标记用来区分"策略给的"和"用户点给的"，
 * 关闭开关时**只撤策略给的那部分**，用户明确批准过的记录不动。
 *
 * ## 什么时候同步
 *
 * [requestSync] 是唯一入口：应用启动、后端变为已连接、用户切换开关、
 * 家族成员变化（安装/卸载自家应用）时各请求一次。内部做了去重与串行化，
 * 重复调用不会打出一堆 IPC。
 */
object FamilyPolicy {

    private const val TAG = "FamilyPolicy"

    /** 与 `SettingsRepositoryImpl` 共用同一份 prefs；键名在这里集中定义。 */
    const val PREFS_NAME = "settings"
    const val KEY_FAMILY_AUTO_GRANT = "family_auto_grant"

    /** 默认开启：这是产品约定（"同签名的软件默认高权限"）。 */
    const val DEFAULT_ENABLED = true

    /** 两次同步之间的最小间隔，避免后端抖动时反复枚举 + 打 IPC。 */
    private const val MIN_SYNC_INTERVAL_MILLIS = 1_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var lastSyncAt = 0L

    @Volatile
    private var lastResult: SyncResult? = null

    /** 最近一次同步的结果，供设置页/诊断展示。 */
    fun lastSync(): SyncResult? = lastResult

    // ---------------------------------------------------------------- 开关

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FAMILY_AUTO_GRANT, DEFAULT_ENABLED)

    /**
     * 切换开关并立即让新策略生效。
     *
     * 注意顺序：**先落盘再同步**。反过来的话，同步中途进程被杀，会出现
     * "存储里还是旧值、但服务端记录已经是新值"的错位，而下次启动又会按旧值同步回去。
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FAMILY_AUTO_GRANT, enabled).apply()
        Log.i(TAG, "family auto grant -> $enabled")
        requestSync(context, if (enabled) "policy-enabled" else "policy-disabled", force = true)
    }

    // ---------------------------------------------------------------- 同步

    /** 请求一次后台同步（不阻塞调用方）。[force] 用于用户主动切换开关时绕过间隔限制。 */
    fun requestSync(context: Context, reason: String, force: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            val now = System.currentTimeMillis()
            if (!force && now - lastSyncAt < MIN_SYNC_INTERVAL_MILLIS) {
                Log.i(TAG, "skip family sync ($reason): within debounce window")
                return@launch
            }
            sync(app, reason)
        }
    }

    /**
     * 把当前策略物化到服务端记录 + 本地存储。可重复调用（幂等）。
     *
     * 全程 `runCatching`：这是"尽力让自家应用更好用"的策略同步，
     * **失败不能让任何调用方崩**——最坏情况退化成"家族成员需要用户手动批准"，
     * 那是安全的默认，而不是一个错误状态。
     */
    suspend fun sync(context: Context, reason: String = "manual"): SyncResult = mutex.withLock {
        val result = runCatching { syncLocked(context, reason) }.getOrElse {
            Log.w(TAG, "family sync failed ($reason)", it)
            SyncResult(enabled = isEnabled(context), error = it.message ?: it.javaClass.simpleName)
        }
        lastSyncAt = System.currentTimeMillis()
        lastResult = result
        result
    }

    private fun syncLocked(context: Context, reason: String): SyncResult {
        val enabled = isEnabled(context)
        val members = FamilyRegistry.members(context, forceRefresh = true)
        val uids = FamilyRegistry.memberUids(context)

        val grants = runCatching { GrantStore(context) }.getOrNull()
            ?: return SyncResult(enabled = enabled, error = "GrantStore unavailable")

        var granted = 0
        var revoked = 0
        var pushed = 0
        val shizukuAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

        for (packageName in members) {
            val uid = uids[packageName] ?: continue
            val backends = declaredBackends(context, packageName)

            if (enabled) {
                val label = labelOf(context, packageName)
                // 只给"它自己声明过的"后端：没申请 Shizuku 的自家应用不该凭空拿到它。
                if (grants.grantFamily(uid, packageName, label, backends)) granted++

                if (PrivilegeBackend.SHIZUKU in backends && shizukuAlive) {
                    if (pushShizukuFlags(uid, ConfigManager.FLAG_ALLOWED)) pushed++
                }
            } else {
                val wasAutoGranted = grants.revokeAutoGranted(uid)
                if (wasAutoGranted) {
                    revoked++
                    // 只有"策略给的"记录被撤销时才动服务端记录；用户明确批准过的保持不变。
                    if (shizukuAlive) pushShizukuFlags(uid, 0)
                }
            }
        }

        val result = SyncResult(
            enabled = enabled,
            members = members,
            granted = granted,
            revoked = revoked,
            shizukuPushed = pushed,
        )
        Log.i(TAG, "family sync ($reason): $result")
        return result
    }

    private fun pushShizukuFlags(uid: Int, value: Int): Boolean = runCatching {
        Shizuku.updateFlagsForUid(uid, ConfigManager.MASK_PERMISSION, value)
        true
    }.getOrElse {
        // 服务端可能没在跑，或该 uid 的包已经卸载。两者都不是错误，
        // 下一次 requestSync 会重试；这里只留痕。
        Log.i(TAG, "cannot push Shizuku flags for uid $uid: ${it.javaClass.simpleName}")
        false
    }

    // ---------------------------------------------------------------- 内部

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 该包声明了哪些后端（读 requestedPermissions，逻辑与 PrivilegeManager 一致）。 */
    private fun declaredBackends(context: Context, packageName: String): Set<PrivilegeBackend> {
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

    private fun labelOf(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(packageName, 0)
        }
        pm.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)

    /** 同步结果，供日志与设置页展示。 */
    data class SyncResult(
        val enabled: Boolean,
        val members: Set<String> = emptySet(),
        val granted: Int = 0,
        val revoked: Int = 0,
        val shizukuPushed: Int = 0,
        val error: String? = null,
    )
}
