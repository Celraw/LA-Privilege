package com.latools.privilege.ui.util

import com.latools.privilege.privilege.PrivilegeManager

/**
 * Returns the raw SELinux status string ("Enforcing", "Permissive", "Disabled", or "Unknown").
 * Reads it through the active privilege backend, so no root is involved.
 * Safe to call from any thread (IO recommended).
 */
fun getSELinuxStatusRaw(): String {
    val result = PrivilegeManager.exec("getenforce")
    val stdout = result.stdoutText.trim()
    val stderr = result.stderrText.trim()

    if (result.isSuccess) {
        return when (stdout) {
            "Enforcing", "Permissive", "Disabled" -> stdout
            else -> "Unknown"
        }
    }

    return if (stderr.endsWith("Permission denied")) {
        "Enforcing"
    } else {
        "Unknown"
    }
}
