package com.latools.privilege.privilege

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.util.Log
import com.latools.privilege.privilegeApp

/**
 * 系统级「防卸载」与「防冻结」。
 *
 * ## 为什么这两件事必须由本模块做
 *
 * | 能力 | 系统 API | 谁能调 |
 * | --- | --- | --- |
 * | 防卸载 | `DevicePolicyManager.setUninstallBlocked` | 只有 **device owner** |
 * | 防冻结 | `cmd deviceidle whitelist` | 需要 shell / root 身份 |
 *
 * 本模块正好两样都有：它自己就是 device owner（`dpm list-owners` 可查），
 * 而且手里有一条 shell 后端。所以工具箱只负责界面开关，实际操作转到这里。
 *
 * ## 两个保护各自管什么
 *
 * **防卸载**（`setUninstallBlocked`）：系统会拒绝该包的 `pm uninstall` 与
 * `pm disable-user`；从设置里点「卸载」也会被拦下。
 *
 * **防冻结**（Doze 白名单）：加入后该包不会因为长时间后台被系统打进 App Standby
 * 的低优先级分组，也不会被 Doze 限制网络与唤醒。这是一部手机上"应用莫名其妙不响应"
 * 最常见的来源。
 *
 * ## 安全边界（很重要）
 *
 * - 这两个操作都**可以被用户随时撤销**，接口设计成显式 `false` 撤销，没有"只能开不能关"；
 * - 本模块**不会**用它来阻止自己被发现：任何开关的真值都通过
 *   [isUninstallBlocked] / [isFreezeExempt] 如实上报。
 *
 * ⚠️ 特别说明：**本模块自身的卸载无法被普通方式完成**（device owner 应用必须先解除
 * device owner 才能卸载），这是 Android 的保护机制，不是这里加的。所以这里默认只保护
 * **工具箱**；要不要连模块一起保护由调用方决定，且必须给用户留可撤销的入口。
 */
object SelfProtection {

    private const val TAG = "SelfProtection"

    /** LA 工具箱的包名 —— 默认要保护的对象。 */
    const val TOOLBOX_PACKAGE = "com.latools.app"

    /** 合法的 Android 包名（与 LaToolsService 里的校验保持一致）。 */
    private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    /** 本模块是否具备做这两件事的前提。 */
    data class Availability(
        val deviceOwner: Boolean,
        val shellBackend: Boolean,
    ) {
        /** 防卸载需要 device owner；防冻结需要 shell 后端。 */
        val canBlockUninstall: Boolean get() = deviceOwner
        val canExemptFreeze: Boolean get() = shellBackend
    }

    fun availability(): Availability {
        val connected = runCatching { PrivilegeManager.status.value.connected }.getOrDefault(false)
        return Availability(
            deviceOwner = DeviceOwnerManager.isDeviceOwner,
            shellBackend = connected,
        )
    }

    // ---- 防卸载 ------------------------------------------------------------

    /**
     * 把 [packageName] 标记为不可卸载 / 不可停用。需要本应用是 device owner。
     *
     * @return true 表示系统接受了这次设置。
     */
    fun setUninstallBlocked(context: Context, packageName: String, blocked: Boolean): Boolean {
        val target = packageName.trim()
        if (!PACKAGE_REGEX.matches(target)) {
            Log.w(TAG, "setUninstallBlocked: invalid package '$packageName'")
            return false
        }
        if (!DeviceOwnerManager.isDeviceOwner) {
            Log.w(TAG, "setUninstallBlocked: not device owner, refusing")
            return false
        }

        return runCatching {
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
                ?: return false
            dpm.setUninstallBlocked(DeviceOwnerManager.adminComponent, target, blocked)
            Log.i(TAG, "uninstall blocked=$blocked for $target")
            true
        }.getOrElse {
            /*
             * 常见失败：不是 device owner、传入的 admin 不是活动管理员、
             * 或该包本身被系统保护（比如设备所有者自身）。
             * 不抛给调用方 —— 界面只需要知道"没成功"，再据此提示。
             */
            Log.w(TAG, "setUninstallBlocked failed for $target", it)
            false
        }
    }

    /** [packageName] 当前是否被标记为不可卸载。 */
    fun isUninstallBlocked(context: Context, packageName: String): Boolean {
        val target = packageName.trim()
        if (target.isEmpty()) return false
        return runCatching {
            val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
            if (DeviceOwnerManager.isDeviceOwner) {
                dpm.isUninstallBlocked(DeviceOwnerManager.adminComponent, target)
            } else {
                dpm.isUninstallBlocked(null, target)
            }
        }.getOrDefault(false)
    }

    // ---- 防冻结 ------------------------------------------------------------

    /**
     * 把 [packageName] 加入 / 移出 Doze 白名单。
     *
     * 走 `cmd deviceidle whitelist`，需要 shell / root 身份 —— 由模块的提权后端执行，
     * 与工具箱无关。
     *
     * @return true 表示命令执行成功。
     */
    fun setFreezeExempt(packageName: String, exempt: Boolean): Boolean {
        val target = packageName.trim()
        if (!PACKAGE_REGEX.matches(target)) {
            Log.w(TAG, "setFreezeExempt: invalid package '$packageName'")
            return false
        }
        val sign = if (exempt) "+" else "-"
        val result = runCatching {
            PrivilegeManager.exec("cmd deviceidle whitelist $sign$target")
        }.getOrElse {
            Log.w(TAG, "setFreezeExempt exec failed for $target", it)
            return false
        }
        /*
         * 注意：这条命令**即使包已经在/不在名单里也会返回 0**，
         * 所以成功与否最终以 isFreezeExempt() 的实际状态为准。
         * 这里只把"命令本身失败"当成失败。
         */
        Log.i(TAG, "freeze exempt=$exempt for $target -> code=${result.code} ${result.stdoutText.take(120)}")
        return result.isSuccess
    }

    /**
     * [packageName] 当前是否在 Doze 白名单里。
     *
     * 解析 `dumpsys deviceidle whitelist` 的输出，每行形如
     * `user,com.example.app,10123`。用逗号包围匹配，避免 `com.foo` 命中 `com.foo.bar`。
     */
    fun isFreezeExempt(packageName: String): Boolean {
        val target = packageName.trim()
        if (target.isEmpty()) return false
        return runCatching {
            val out = PrivilegeManager.exec("dumpsys deviceidle whitelist").stdoutText
            out.lineSequence().any { line -> line.contains(",$target,") }
        }.getOrDefault(false)
    }
}
