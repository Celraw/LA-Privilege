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

        /** Shizuku's API permission; the older alias is still in use. */
        private val SHIZUKU_PERMISSIONS = setOf(
            "moe.shizuku.manager.permission.API_V23",
            "moe.shizuku.manager.permission.API",
        )

        /** Dhizuku's API permission. */
        private const val DHIZUKU_PERMISSION = "com.rosan.dhizuku.permission.API"

        /**
         * The backends an app declares by requesting the matching API
         * permission. These are the only ones it can ever be granted, so an app
         * that only asks for Dhizuku never shows a Shizuku switch.
         */
        fun declaredBy(requestedPermissions: Collection<String>?): Set<PrivilegeBackend> {
            val requested = requestedPermissions ?: return emptySet()
            return buildSet {
                if (requested.any { it in SHIZUKU_PERMISSIONS }) add(SHIZUKU)
                if (DHIZUKU_PERMISSION in requested) add(DHIZUKU)
            }
        }
    }
}
