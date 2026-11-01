package com.latools.privilege.privilege

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import com.latools.privilege.receiver.PrivilegeDeviceAdminReceiver
import com.latools.privilege.privilegeApp
/**
 * Activates the **device owner** (Dhizuku) compatibility layer.
 *
 * This is never silent: the user presses "激活设备所有者", and only then do we
 * run `dpm set-device-owner` through the already-activated shell backend.
 *
 * Android refuses to set a device owner while the device still carries accounts
 * or profiles, so a failure is turned into an explicit checklist for the user
 * instead of a raw error dump.
 */
object DeviceOwnerManager {

    /** Diagnostic item shown to the user when activation is refused. */
    data class Blocker(val title: String, val detail: String)

    data class ActivationResult(
        val success: Boolean,
        val rawOutput: String,
        val blockers: List<Blocker>,
    )

    /** Whether this app already owns the device. */
    val isDeviceOwner: Boolean
        get() = runCatching {
            val dpm = privilegeApp.getSystemService(DevicePolicyManager::class.java)
            dpm?.isDeviceOwnerApp(privilegeApp.packageName) == true
        }.getOrDefault(false)

    /** The component we ask Android to promote. */
    val adminComponent: ComponentName
        get() = ComponentName(privilegeApp, PrivilegeDeviceAdminReceiver::class.java)

    /**
     * Run the activation. Must be called from a background thread; the caller
     * is responsible for having the user press the button first.
     */
    fun activate(): ActivationResult {
        if (isDeviceOwner) {
            return ActivationResult(true, "已是设备拥有者", emptyList())
        }

        val command = "dpm set-device-owner ${adminComponent.flattenToString()}"
        val primary = PrivilegeManager.exec(command)
        /*
         * 第三方 Shizuku 客户端兜底：模块的 ShizukuBackend 走标准 Shizuku API，
         * 不依赖本模块是否作为服务端运行。模块自己的后端没连上时（例如用户只装了
         * 原版 Shizuku 并授权了本模块），仍可以用第三方 Shizuku 执行 dpm。
         */
        val result = if (primary.isSuccess) {
            primary
        } else {
            runCatching { ShizukuBackend(privilegeApp).exec(command) }.getOrNull()
                ?.takeIf { it.isSuccess }
                ?: primary
        }
        val output = result.mergedText

        // Some OEM builds print nothing on success; trust the real state check.
        val success = isDeviceOwner || output.contains("Success", ignoreCase = true)
        return ActivationResult(
            success = success,
            rawOutput = output.ifBlank { "命令无输出" },
            blockers = if (success) emptyList() else diagnose(output),
        )
    }

    /**
     * Stop being the device owner.
     *
     * `dpm remove-active-admin` cannot remove an *active* device owner - Android
     * refuses to let an owner drop itself that way, which is why the button used
     * to do nothing at all. The supported route is the owner clearing itself
     * through [DevicePolicyManager.clearDeviceOwnerApp], which needs no shell and
     * therefore also works when no backend is connected. The shell command stays
     * as a fallback for admins that are still removable.
     */
    fun deactivate(): Boolean {
        if (!isDeviceOwner) return true

        val cleared = runCatching {
            privilegeApp.getSystemService(DevicePolicyManager::class.java)
                ?.clearDeviceOwnerApp(privilegeApp.packageName)
            !isDeviceOwner
        }.getOrDefault(false)
        if (cleared) return true

        runCatching {
            privilegeApp.getSystemService(DevicePolicyManager::class.java)
                ?.removeActiveAdmin(adminComponent)
        }

        val removed = PrivilegeManager.exec(
            "dpm remove-active-admin ${adminComponent.flattenToString()}"
        ).isSuccess

        return !isDeviceOwner && removed
    }

    /**
     * Map Android's refusal reasons onto the concrete things the user must turn
     * off. The checklist is deliberately OEM-aware: MIUI/HyperOS and ColorOS
     * block device-owner setup through cloud services, app cloning and phone
     * clones rather than plain accounts only.
     */
    private fun diagnose(output: String): List<Blocker> {
        val text = output.lowercase()
        val blockers = mutableListOf<Blocker>()

        val accountRelated = text.contains("account") || text.contains("already some accounts")
        val ownerRelated = text.contains("device owner") || text.contains("already has")

        if (accountRelated || output.isBlank()) {
            blockers += Blocker(
                "应用账户 / 系统账户",
                "设置 → 账号与同步：移除已登录的所有账户（含应用内账户）。"
            )
            blockers += Blocker(
                "设备云服务",
                "设置 → 小米账号 / 云服务：退出云服务、关闭「查找设备」，否则设备被视为已有账户。"
            )
        }
        if (accountRelated || ownerRelated) {
            blockers += Blocker(
                "应用双开",
                "设置 → 应用设置 → 应用双开：关闭全部双开应用（双开会创建额外用户空间）。"
            )
            blockers += Blocker(
                "手机分身 / 第二空间",
                "设置 → 特色功能 / 隐私保护：关闭手机分身、第二空间、隐私空间等第二用户。"
            )
        }
        if (ownerRelated) {
            blockers += Blocker(
                "已存在设备拥有者",
                "设备上已有其它设备拥有者（例如 com.rosan.dhizuku）。需要先移除它，本应用才能接管。"
            )
        }
        if (text.contains("not allowed") || text.contains("security")) {
            blockers += Blocker(
                "系统安全策略拒绝",
                "部分机型需先关闭「开发者选项 → 设备所有者保护 / 安全加固」或在电脑上执行同样的 dpm 命令。"
            )
        }
        if (blockers.isEmpty()) {
            blockers += Blocker(
                "未识别的拒绝原因",
                "未匹配到已知原因。原始输出：${output.take(300).ifBlank { "（命令无输出）" }}"
            )
        }
        return blockers
    }
}
