package com.latools.privilege.server

import com.latools.privilege.privilege.PrivilegeBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackendAuthorizationTest {

    @Test
    fun `grant for inactive backend cannot authorize active backend`() {
        val result = BackendAuthorization.select(PrivilegeBackend.SHIZUKU) {
            it == PrivilegeBackend.DHIZUKU
        }

        assertNull(result)
    }

    @Test
    fun `active backend grant returns same backend`() {
        val result = BackendAuthorization.select(PrivilegeBackend.DHIZUKU) {
            it == PrivilegeBackend.DHIZUKU
        }

        assertEquals(PrivilegeBackend.DHIZUKU, result)
    }

    @Test
    fun `no backend is never authorized`() {
        assertNull(BackendAuthorization.select(PrivilegeBackend.NONE) { true })
    }
}
