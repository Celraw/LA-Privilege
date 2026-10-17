package com.latools.privilege.server

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.latools.privilege.ILaToolsService
import com.latools.privilege.family.FamilyPolicy
import com.latools.privilege.family.FamilyRegistry
import com.latools.privilege.grant.GrantStore
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.ShellResult
import com.latools.privilege.privilege.SelfProtection
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.server.ServerConstants

/**
 * LA 工具箱的**专属高权限通道**。
 *
 * ## 它与 IPrivilegeService（权限中枢）的分工
 *
 * ```
 * IPrivilegeService   权限中枢：任何应用可申请 → 用户批准 → exec/文件读写
 * ILaToolsService     专属通道：只有同签名家族可调用 → 免批准 → 额外管理能力
 * ```
 *
 * 两条通道**不是替代关系**：
 *   · 第三方应用走中枢，能不能用取决于用户在授权列表里的选择；
 *   · 自家应用（LA 工具箱）走专属通道，属于"我们自己的代码"，默认放行，
 *     而且多拿到几个只该我们自己人碰的开关（保护名单、家族策略、复活）。
 *
 * ## 为什么"专属"必须靠签名，而不是靠包名或清单权限
 *
 * 包名可以伪造（装一个同名包？不行，但可以装一个改过包名的仿冒应用来猜）——
 * 更准确地说：包名是**声明**，签名才是**证明**。清单权限（signature 级）虽然也能
 * 达到同样效果，但它要求 LA 工具箱改清单；而本模块的定位是"自家应用开箱即用"，
 * 所以选择在实现里逐调用校验签名。判据与 [CommandGuard]、[FamilyRegistry] 完全一致，
 * 不引入第三套"谁是自己人"的定义。
 */
class LaToolsService : Service() {

    private val binder = object : ILaToolsService.Stub() {

        override fun getApiVersion(): Int = API_VERSION

        override fun getStatus(): String {
            requireFamily()
            return buildStatus()
        }

        override fun exec(command: String): Array<String> {
            val packageName = requireFamily()
            Log.i(TAG, "exec from $packageName uid=${Binder.getCallingUid()} cmd=${command.take(200)}")
            return ShellResult.toTriple(PrivilegeManager.exec(command))
        }

        override fun isFamily(packageName: String?): Boolean {
            requireFamily()
            return FamilyRegistry.isFamily(this@LaToolsService, packageName)
        }

        override fun isFamilyAutoGrant(): Boolean {
            requireFamily()
            return FamilyPolicy.isEnabled(this@LaToolsService)
        }

        override fun setFamilyAutoGrant(enabled: Boolean): Boolean {
            val caller = requireFamily()
            Log.i(TAG, "family auto grant -> $enabled (by $caller)")
            FamilyPolicy.setEnabled(this@LaToolsService, enabled)
            return FamilyPolicy.isEnabled(this@LaToolsService)
        }

        override fun setProtected(packageName: String?, protect: Boolean): Boolean {
            val caller = requireFamily()
            val target = packageName?.trim().orEmpty()
            if (!isValidPackageName(target)) return false
            if (!isInstalled(target)) {
                // 不存在的包进名单没有意义，而且会让守卫把攻击者的错别字当成目标匹配。
                Log.w(TAG, "setProtected: $target is not installed (caller=$caller)")
                return false
            }
            val changed = ProtectionStore.update(this@LaToolsService, target, protect)
            Log.i(TAG, "setProtected $target -> $protect (changed=$changed, caller=$caller)")
            return true
        }

        override fun bringToFront(packageName: String?): Boolean {
            requireFamily()
            val target = packageName?.trim().orEmpty()
            if (!isValidPackageName(target) || !isInstalled(target)) return false
            /*
             * 用 LAUNCHER intent 拉起，而不是 `am start -n <组件>`：
             * 后者需要先 resolve 出组件名，多一次 shell 往返，且对没有显式
             * LAUNCHER 组件的应用会失败。monkey 的语义就是"点一下桌面图标"。
             */
            val result = PrivilegeManager.exec(
                "monkey -p $target -c android.intent.category.LAUNCHER 1"
            )
            Log.i(TAG, "bringToFront $target -> code=${result.code}")
            return result.isSuccess
        }

        /**
         * 接收「静默唤醒」令牌并持久化。
         *
         * 调用方必须是同签名家族（[requireFamily] 已校验）—— 这正是这个交换安全的
         * 依据：令牌**不硬编码在任何 APK 里**，只经这条已校验的通道传递。
         *
         * 令牌格式校验：必须是 64 个 hex 字符（工具箱侧是 32 字节 SecureRandom）。
         * 不做格式校验的话，一个空串或超长字符串会被写进 prefs，之后每次唤醒
         * 都带着错的令牌去调用，表现为"静默唤醒一直失败"却看不出原因。
         */
        override fun setWakeToken(token: String?): Boolean {
            val caller = requireFamily()
            val value = token?.trim().orEmpty()
            if (!WAKE_TOKEN_REGEX.matches(value)) {
                Log.w(TAG, "setWakeToken rejected from $caller: bad format (len=${value.length})")
                return false
            }
            return WakeTokenStore.save(this@LaToolsService, value).also { ok ->
                Log.i(TAG, "setWakeToken from $caller -> saved=$ok")
            }
        }

        // ---- 自我保护（系统级防卸载 / 防冻结）------------------------------
        //
        // 这两组操作真正实现放在 SelfProtection 里，这里只做三件事：
        //   1. 过家族闸门（requireFamily）—— 不能让任意应用开关我们的保护；
        //   2. 校验包名；
        //   3. 把结果如实回报给工具箱。

        /**
         * 系统级防卸载。需要本模块是 device owner，否则返回 false
         * （工具箱据此提示"请先激活设备所有者"）。
         */
        override fun setUninstallBlocked(packageName: String?, blocked: Boolean): Boolean {
            val caller = requireFamily()
            val target = packageName?.trim().orEmpty()
            if (!isValidPackageName(target)) {
                Log.w(TAG, "setUninstallBlocked: invalid package '$packageName' from $caller")
                return false
            }
            /*
             * 只允许拦"我们自己人"（模块自身 + 同签名家族）。
             *
             * `setUninstallBlocked` 对 device owner 是全权的 —— 能拦任意包，包括系统应用。
             * 而调用方工具箱只是个普通应用：万一被二次打包/注入，或以后加个
             * "帮我保护这个应用"的功能，就能拿着设备所有者权限去拦任何东西。
             * 权限不该比职责大，所以这里把目标收窄到本功能的真实用途。
             */
            if (!isOwnPackage(target)) {
                Log.w(TAG, "setUninstallBlocked: refused non-family package '$target' (caller=$caller)")
                return false
            }
            val ok = SelfProtection.setUninstallBlocked(this@LaToolsService, target, blocked)
            Log.i(TAG, "setUninstallBlocked $target -> $blocked (ok=$ok, caller=$caller)")
            return ok
        }

        override fun isUninstallBlocked(packageName: String?): Boolean {
            requireFamily()
            val target = packageName?.trim().orEmpty()
            if (target.isEmpty()) return false
            return SelfProtection.isUninstallBlocked(this@LaToolsService, target)
        }

        /**
         * 该包是否属于"我们自己人"：模块自身，或与本模块同签名的家族应用。
         *
         * 只用于限制防卸载的作用域 —— 安全边界仍由 [requireFamily] 负责，
         * 所以这里用注册表即可，不必逐次校验签名。
         */
        private fun isOwnPackage(target: String): Boolean {
            if (target == packageName) return true
            return runCatching { FamilyRegistry.packages(this@LaToolsService) }
                .getOrDefault(emptySet())
                .contains(target)
        }

        /**
         * 防停用 / 防冻结：启停看护脚本。
         *
         * 与防卸载不同，这条**不需要 device owner**，只需要 shell 后端 ——
         * 看护脚本做的是 `pm enable`（救回被停用的应用）与 `am start`（救回被杀的应用），
         * 这两件事 shell 就够。
         *
         * 看护对象是同签名家族（含工具箱）与模块自己，见 [KeepAliveManager.watchList]。
         */
        override fun setFreezeGuard(enabled: Boolean): Boolean {
            val caller = requireFamily()
            val ok = SelfProtection.setFreezeGuard(this@LaToolsService, enabled)
            Log.i(TAG, "setFreezeGuard -> $enabled (ok=$ok, caller=$caller)")
            return ok
        }

        override fun isFreezeGuard(): Boolean {
            requireFamily()
            return SelfProtection.isFreezeGuard()
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "LA Tools channel bound")
        return binder
    }

    // ---------------------------------------------------------------- 闸门

    /**
     * 每个方法的第一句：确认调用方是"我们自己人"。
     *
     * 放在**方法内部**而不是 [onBind]，是因为 onBind 返回 null 会让客户端拿到一个
     * 难以理解的空 binder；而在方法里抛 SecurityException，客户端能拿到一句
     * 可读的拒绝原因（与 Dhizuku/Shizuku 两条通道的措辞保持一致）。
     *
     * @return 调用方包名（用于日志）
     */
    private fun requireFamily(): String {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return applicationContext.packageName

        val packageName = runCatching {
            packageManager.getPackagesForUid(uid)?.firstOrNull()
        }.getOrNull()

        if (FamilyRegistry.isFamily(this, packageName)) {
            return packageName ?: "uid=$uid"
        }

        Log.w(TAG, "deny ILaToolsService: uid=$uid pkg=$packageName is not same-signed")
        // 让用户看得见：有人（不是自家应用）在试探专属通道。
        BlockedEventNotifier.notify(
            target = ServerConstants.TOOLBOX_APPLICATION_ID,
            command = "尝试调用 LA 工具箱专属通道（签名不符，已拒绝）",
            uid = uid,
            caller = packageName,
        )
        throw SecurityException(
            "Privilege Denial: ILaToolsService 只服务于与本模块同签名的应用" +
                "（调用方 ${packageName ?: "uid=$uid"}）",
        )
    }

    // ---------------------------------------------------------------- 辅助

    private fun buildStatus(): String {
        val status = PrivilegeManager.status.value
        val sync = FamilyPolicy.lastSync()
        val json = JSONObject()
        json.put("apiVersion", API_VERSION)
        json.put("activeBackend", status.activeBackend.id)
        json.put("shizukuGranted", status.shizukuGranted)
        json.put("dhizukuGranted", status.dhizukuGranted)
        json.put("uid", status.uid)
        json.put("familyAutoGrant", FamilyPolicy.isEnabled(this))
        json.put(
            "familyMembers",
            JSONArray(FamilyRegistry.packages(this).toList()),
        )
        json.put(
            "protectedPackages",
            JSONArray(CommandGuard.protectedSnapshot().toList()),
        )
        json.put(
            "familySync",
            JSONObject().apply {
                put("enabled", sync?.enabled ?: false)
                put("granted", sync?.granted ?: 0)
                put("revoked", sync?.revoked ?: 0)
                put("shizukuPushed", sync?.shizukuPushed ?: 0)
                sync?.error?.let { put("error", it) }
            },
        )
        json.put(
            "grantedCount",
            runCatching { GrantStore(this@LaToolsService).all().size }.getOrDefault(0),
        )
        return json.toString()
    }

    /** 包名合法性：只允许 Android 包名允许的字符，避免任何拼接进 shell 的机会。 */
    private fun isValidPackageName(packageName: String): Boolean =
        packageName.isNotEmpty() && PACKAGE_NAME_REGEX.matches(packageName)

    private fun isInstalled(packageName: String): Boolean = runCatching {
        val pm: PackageManager = packageManager
        pm.getApplicationInfo(packageName, 0)
        true
    }.getOrDefault(false)

    companion object {
        private const val TAG = "LaToolsService"

        /** 契约版本。 */
        const val API_VERSION = 2

        /** 绑定用的 action（LA 工具箱按这个 action + 显式包名来 bind）。 */
        const val ACTION_BIND = "com.latools.privilege.action.LA_TOOLS_SERVICE"

        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

        /** 「静默唤醒」令牌：64 个 hex 字符（工具箱侧 32 字节 SecureRandom 的十六进制）。 */
        private val WAKE_TOKEN_REGEX = Regex("^[a-f0-9]{64}$")
    }
}