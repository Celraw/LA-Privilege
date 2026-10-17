package com.latools.privilege.privilege

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「某一层是否生效」的判定。
 *
 * ## 这个测试守的是一个真实发生过的显示 bug
 *
 * 用户报告：**Shizuku 没激活、只激活了 Dhizuku 时，页面把 Shizuku 卡片
 * 显示成"已激活 · 当前身份 uid=xxx"**，而那个 uid 既不是 2000 也不是 0
 * （是 Dhizuku 那条路的身份）。
 *
 * 根因是判定写成了 `status.connected` —— 它的含义是"**任意**后端可用"，
 * 只激活 Dhizuku 时同样为 true。
 *
 * 所以这里把 `connected` 和 `isShizukuActive()` 的**区别**钉死：
 * 只要有人再把判定写回 connected，下面的用例就会红。
 */
class PrivilegeLayerActiveTest {

    @Test
    fun dhizukuOnlyDoesNotCountAsShizukuActive() {
        val status = PrivilegeStatus(
            activeBackend = PrivilegeBackend.DHIZUKU,
            dhizukuAvailable = true,
            dhizukuGranted = true,
            uid = 2000, // 故意给一个既非 0 也非"Shizuku 身份"的值，模拟用户看到的情况
        )

        // 这正是当初被误用的判据：它为 true，但 Shizuku 层其实是空的
        assertTrue("connected 对任意后端都为 true", status.connected)

        assertFalse("Dhizuku 生效不代表 Shizuku 生效", status.isShizukuActive())
        assertTrue(status.isDhizukuActive())
    }

    @Test
    fun shizukuActiveIsRecognised() {
        val status = PrivilegeStatus(
            activeBackend = PrivilegeBackend.SHIZUKU,
            shizukuInstalled = true,
            shizukuRunning = true,
            shizukuGranted = true,
            uid = 2000,
        )
        assertTrue(status.isShizukuActive())
        assertFalse(status.isDhizukuActive())
        assertTrue(status.connected)
    }

    @Test
    fun nothingActiveMeansNeitherLayer() {
        val status = PrivilegeStatus()
        assertFalse(status.connected)
        assertFalse(status.isShizukuActive())
        assertFalse(status.isDhizukuActive())
    }

    @Test
    fun dhizukuGrantedAloneCountsAsDhizukuActive() {
        // activeBackend 还没来得及更新、但授权已经到手的情况：
        // Dhizuku 层应当算"生效"，否则界面会闪一下"未激活"。
        val status = PrivilegeStatus(activeBackend = PrivilegeBackend.NONE, dhizukuGranted = true)
        assertTrue(status.isDhizukuActive())
        assertFalse(status.isShizukuActive())
    }

    @Test
    fun rootModeIsStillShizukuLayer() {
        // 用设备已有 root 一键激活时，服务端身份是 uid 0，但它仍然属于 Shizuku 层
        // （走的是同一个内置服务端），不能被判成"Shizuku 未激活"。
        val status = PrivilegeStatus(activeBackend = PrivilegeBackend.SHIZUKU, uid = 0)
        assertTrue(status.isShizukuActive())
        assertTrue("uid=0 就是 root 模式", status.isRoot)
    }
}
