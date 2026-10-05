package com.latools.privilege.privilege

/**
 * Which privileged execution layer is currently driving the app.
 *
 * Both backends are non-root: [SHIZUKU] talks to the Shizuku/Sui service and
 * runs commands as the shell user (or root only if the user started Shizuku
 * with root), [DHIZUKU] talks to a device-owner service and runs commands as
 * the device owner identity.
 */
enum class PrivilegeBackend(val id: String, val displayName: String) {
    NONE("none", "未连接"),
    SHIZUKU("shizuku", "Shizuku"),
    DHIZUKU("dhizuku", "Dhizuku"),
    ;

    companion object {
        fun fromId(id: String?): PrivilegeBackend =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}
