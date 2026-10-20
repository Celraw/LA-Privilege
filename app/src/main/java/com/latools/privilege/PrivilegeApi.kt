package com.latools.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcelable
import androidx.annotation.Keep
import androidx.compose.runtime.Immutable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilegeApp

/**
 * The API surface the whole UI talks to.
 *
 * Historically this object was the JNI bridge straight into the KernelSU
 * kernel module. It is now a **facade over Shizuku / Dhizuku**: the shape of
 * every member is unchanged so the Manager UI keeps working untouched, but all
 * data comes from [PrivilegeManager] and the exported grant list instead of a
 * kernel supercall. Nothing here requires root.
 */
object PrivilegeApi {

    /** Kept for callers that gate features on a minimum "uapi" version. */
    const val MINIMAL_SUPPORTED_KERNEL = 0

    /** uid Shizuku uses when it was started over ADB. */
    const val SHELL_UID = 2000

    /**
     * Contract version of this facade. Kernel and manager sides are always the
     * same build here, which keeps the "kernel/manager out of sync" banners in
     * the UI from ever firing.
     */
    const val API_VERSION = 1

    private val prefs: android.content.SharedPreferences
        get() = privilegeApp.getSharedPreferences("privilege_api", Context.MODE_PRIVATE)

    private val status get() = PrivilegeManager.status.value

    // ---- backend status ----------------------------------------------------

    /** Non-negative when a backend is connected, -1 otherwise. */
    val version: Int get() = if (status.connected) API_VERSION else -1

    /** Replaces the old "is the kernel module loaded" check. */
    val isManager: Boolean get() = status.connected

    /*
     * 这里原先还有一组 KernelSU 专有状态，现在全部删除：
     *
     *     isSafeMode / isLkmMode / isLkmBundled / isLateLoadMode / isPrBuild
     *     kernelUAPIVersion / MINIMAL_SUPPORTED_KERNEL / FLAG_KSU_NO_NEW_PRIVS
     *
     * 它们描述的都是**内核模块的状态**（LKM 有没有加载、是不是 PR 构建、内核 UAPI 版本、
     * 安全模式）。本模块只走 Shizuku / Dhizuku，两个后端都在用户态 —— 没有内核模块，
     * 这些概念在这里没有对应的实体，全都只能返回常量 false/0。
     *
     * 保留它们的唯一后果是：读者会以为"还有一个内核层可以配"，而排查时又找不到它。
     * 逐个 grep 确认过外部调用方为零（isLkmMode / isLateLoadMode 只剩设置层的
     * 同名包装函数，见下方说明）。
     *
     * `managerUAPIVersion` 保留 —— 它被 HomeViewModel 用来显示模块自己的版本号，
     * 与内核无关（虽然名字里的 UAPI 也是历史遗留）。
     */

    val managerUAPIVersion: Int get() = API_VERSION

    fun isFullFeatured(): Boolean = isManager

    // ---- per-app grants (used to be the root allowlist) --------------------

    /** Number of apps currently authorised to borrow this module's privilege. */
    fun getSuperuserCount(): Int = PrivilegeManager.grantedAppCount()

    /*
     * `uidShouldUmount(uid)` 已删除。
     *
     * 它原本回答"这个应用是否需要卸载挂在它命名空间里的内核模块"，返回恒为 false。
     * 在 Shizuku 路径下这个动作不存在（没有任何东西挂载到应用命名空间），
     * 所以它只是把"永远不需要卸载"这件事包装成了一个看起来可查的接口。
     *
     * 调用方 SuperUserViewModel 现在直接不再询问这个问题。
     */

    /**
     * 把包名解析成 uid；解析不出来返回 -1。
     *
     * 授权记录是按 **uid** 存的，而界面多数时候只拿得到包名（或一个可能为空的 key），
     * 所以这一步是必需的翻译。用 `runCatching` 兜住：包可能已被卸载，
     * 那种情况下 `getApplicationInfo` 会抛 NameNotFoundException —— 这不是错误，
     * 只是"这个包不在了"，返回 -1 让上层当作"无授权记录"处理即可。
     */
    private fun resolveUid(packageName: String): Int {
        if (packageName.isBlank()) return -1
        return runCatching {
            val pm = privilegeApp.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            info.uid
        }.getOrDefault(-1)
    }

    /**
     * Profile of an app: [Profile.allowSu] now means "this app may use the
     * central privilege service".
     */
    fun getAppProfile(
        key: String?,
        uid: Int,
        /**
         * 批量加载应用列表时传 false：对「没有声明 Shizuku / Dhizuku 权限」的应用跳过
         * Shizuku flags 查询。它不可能拿到那份授权，问了只是多一次 IPC。
         */
        checkShizukuFlags: Boolean = true,
    ): Profile {
        val resolvedUid = if (uid > 0) uid else resolveUid(key.orEmpty())
        val record = PrivilegeManager.grantedApps().firstOrNull { it.uid == resolvedUid }
        val allowShizuku = PrivilegeManager.isGrantedFor(
            resolvedUid,
            PrivilegeBackend.SHIZUKU,
            checkShizukuFlags,
        )
        val allowDhizuku = PrivilegeManager.isGrantedFor(resolvedUid, PrivilegeBackend.DHIZUKU)
        val blocked = if (checkShizukuFlags) {
            PrivilegeManager.isBlocked(resolvedUid)
        } else {
            PrivilegeManager.localBlocked(resolvedUid)
        }
        return Profile(
            name = key ?: record?.packageName.orEmpty(),
            currentUid = if (resolvedUid > 0) resolvedUid else 0,
            allowSu = allowShizuku || allowDhizuku,
            allowShizuku = allowShizuku,
            allowDhizuku = allowDhizuku,
            blocked = blocked,
            /*
             * 「完全信任」是独立于 backend 授权的一项授权，所以直接读记录本身，
             * 而不是从 allowShizuku/allowDhizuku 推导 —— 它俩语义不同：
             * backend 授权 = 允许模块替你执行命令（可审计）；
             * trusted      = 允许你自建 shell 服务（模块看不到你在干什么）。
             */
            trusted = record?.trusted == true,
        )
    }

    /**
     * 切换某个应用的「完全信任此软件」。
     *
     * 与 [setAppProfile] 分开是因为它**不在同一条授权链上**：
     * 它不解锁任何 backend，只解锁"自建 shell 服务"这一个高危能力，
     * 而且修改时不该顺带触碰 backend 授权（避免用户在别的页面改了开关
     * 却不小心把信任状态一起重置）。
     *
     * @return false 表示该应用还没有授权记录（不能凭空信任一个未授权的应用）
     */
    fun setAppTrusted(uid: Int, trusted: Boolean): Boolean =
        PrivilegeManager.setAppTrusted(uid, trusted)

    fun setAppProfile(profile: Profile?): Boolean {
        if (profile == null) return false
        val uid = if (profile.currentUid > 0) profile.currentUid else resolveUid(profile.name)
        if (uid <= 0) return false

        val (packageName, label) = PrivilegeManager.describeUid(uid)
        val resolvedName = packageName.ifBlank { profile.name }

        if (!PrivilegeManager.setBlocked(uid, resolvedName, label, profile.blocked)) return false
        if (profile.blocked) return true

        // An app can only ever hold the backends it declares, so reconcile
        // against those instead of trusting the incoming flags one by one.
        val declared = PrivilegeManager.declaredBackends(resolvedName)
        declared.forEach { backend ->
            val wanted = when (backend) {
                PrivilegeBackend.SHIZUKU -> profile.allowShizuku
                PrivilegeBackend.DHIZUKU -> profile.allowDhizuku
                PrivilegeBackend.NONE -> false
            }
            if (wanted) {
                if (!PrivilegeManager.grantApp(uid, resolvedName, label, backend)) return false
            } else {
                PrivilegeManager.revokeApp(uid, backend)
            }
        }
        return true
    }

    fun getUserName(uid: Int): String? = runCatching {
        privilegeApp.packageManager.getPackagesForUid(uid)?.firstOrNull()
    }.getOrNull()

    // ---- feature toggles ---------------------------------------------------
    /*
     * 这里原先有一整套"内核特性开关"，现在全部删除：
     *
     *     isSuEnabled / setSuEnabled                    经典 su 兼容
     *     isKernelUmountEnabled / setKernelUmountEnabled 卸载内核模块
     *     isSelinuxHideEnabled / setSelinuxHideEnabled   向应用隐藏 SELinux 状态
     *     isDefaultUmountModules / setDefaultUmountModules
     *
     * 它们的实现都只是 `prefs.edit { putBoolean(...) }`，**不改变任何行为** ——
     * 因为对应的内核机制在本模块里根本不存在（只走 Shizuku / Dhizuku，全在用户态）。
     * 逐个 grep 确认零调用方后整批删除。
     *
     * 保留它的后果是：设置页看着有几个"高级开关"，用户拨了却什么也不会发生 ——
     * 对安全类应用来说，"看起来有开关但没作用"比没有开关更糟。
     */

    // ---- per-app grants (used to be the root allowlist) --------------------

    @Keep
    @Immutable
    @Parcelize
    @Serializable
    data class Profile(
        val name: String,
        // current uid for the package, this is convivent for kernel to check
        // if the package name doesn't match uid, then it should be invalidated.
        val currentUid: Int = 0,

        // if this is true, the app may borrow this module's privilege
        val allowSu: Boolean = false,

        // Per-backend grants. allowSu stays as the "holds anything at all"
        // summary; these two are what the switches actually drive.
        val allowShizuku: Boolean = false,
        val allowDhizuku: Boolean = false,
        val blocked: Boolean = false,

        /**
         * 「完全信任此软件」—— 用户为该应用单独开启的开关。
         *
         * 开启后该应用可以**自建 shell 用户服务**（Shizuku 的 bindUserService）。
         * 这是模块默认不给的能力，因为它会让该应用绕过模块的全部命令拦截：
         * 用户服务进程里执行什么命令，模块看不见（实测确认，见 SignatureGuard）。
         *
         * 只对已有授权记录的应用有效。
         */
        val trusted: Boolean = false,

        /*
         * 曾经这里还有整套 KernelSU root profile 字段（uid/gid/groups/capabilities/
         * context/namespace/rules/flags/umountModules）。
         *
         * 在 Shizuku / Dhizuku 路径下它们**没有任何读取方** —— 逐个 grep 确认后删除。
         *
         * rootUseDefault / nonRootUseDefault 必须**留着**：它们仍有范围外的读取方，
         * 见 data/model/AppInfo.kt 的 hasCustomProfile —— 用「配置是否还是默认值」
         * 判断该应用是否被用户改过，因此不能跟着 root 字段一起删。
         */
        val rootUseDefault: Boolean = true,
        val nonRootUseDefault: Boolean = true,
    ) : Parcelable {
        constructor() : this("")
    }
}
