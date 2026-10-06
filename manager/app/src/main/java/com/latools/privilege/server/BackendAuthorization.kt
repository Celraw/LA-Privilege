package com.latools.privilege.server

import com.latools.privilege.privilege.PrivilegeBackend

/** Pure authorization rule shared by Binder entry points and unit tests. */
internal object BackendAuthorization {
    fun select(
        active: PrivilegeBackend,
        isGranted: (PrivilegeBackend) -> Boolean,
    ): PrivilegeBackend? = active.takeIf {
        it != PrivilegeBackend.NONE && isGranted(it)
    }
}
