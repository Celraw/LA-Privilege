package com.latools.privilege.privilege

/**
 * Snapshot of everything the UI and the exported service need to know about
 * the current privilege providers.
 */
data class PrivilegeStatus(
    val activeBackend: PrivilegeBackend = PrivilegeBackend.NONE,
    /** Shizuku app installed on the device. */
    val shizukuInstalled: Boolean = false,
    /** Shizuku binder is alive. */
    val shizukuRunning: Boolean = false,
    /** This app holds the Shizuku permission. */
    val shizukuGranted: Boolean = false,
    /** Some device owner app is present that speaks the Dhizuku protocol. */
    val dhizukuAvailable: Boolean = false,
    /** Dhizuku granted this app the privileged API. */
    val dhizukuGranted: Boolean = false,
    /** uid commands run as (2000 for ADB, 0 for root). -1 when unknown. */
    val uid: Int = -1,
    /** Version reported by the active backend, when it exposes one. */
    val backendVersion: String? = null,
    /** Non-null when the last backend interaction failed. */
    val lastError: String? = null,
) {
    /** A backend is ready to execute commands. */
    val connected: Boolean get() = activeBackend != PrivilegeBackend.NONE

    /** The backend happens to run as root (user started Shizuku with root). */
    val isRoot: Boolean get() = uid == 0

    /** True when at least one provider is installed/usable at all. */
    val hasAnyProvider: Boolean get() = shizukuInstalled || dhizukuAvailable
}

/**
 * Shizuku 层是否**真的**在生效。
 *
 * ⚠️ 不要用 [PrivilegeStatus.connected] 代替它：那个的含义是"**任意**后端可用"。
 * 只激活了 Dhizuku 时 `connected` 也是 true，于是界面会把 Shizuku 卡片显示成
 * "已激活 · 当前身份 uid=xxx"（那个 uid 其实是 Dhizuku 的）——
 * 这是实际发生过的一次误显示，用户看到的 uid 既不是 2000 也不是 0。
 *
 * 判断"某一层是否生效"必须具体到 [PrivilegeStatus.activeBackend] 是谁。
 */
fun PrivilegeStatus.isShizukuActive(): Boolean = activeBackend == PrivilegeBackend.SHIZUKU

/** Dhizuku 层是否生效。理由同 [isShizukuActive]。 */
fun PrivilegeStatus.isDhizukuActive(): Boolean =
    activeBackend == PrivilegeBackend.DHIZUKU || dhizukuGranted
