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
