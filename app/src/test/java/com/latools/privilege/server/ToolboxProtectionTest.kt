package com.latools.privilege.server

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「动工具箱就拦」的验收测试。
 *
 * ## 这份测试回答的问题
 *
 * 用户要求：**凡是会影响工具箱的命令都要拦** —— 冻结、卸载、改任何权限。
 * 这类规则散落在两处（[CommandPolicy.isSecurityTamper] 的"篡改"与
 * [CommandPolicy.findTarget] 的"目标匹配"），单看某一处很容易以为有洞。
 *
 * 所以这里按**用户能想到的攻击写法**逐条断言，只要任何一条落到"不拦"，
 * 就说明防护有缺口，测试会直接红。
 *
 * 判定口径 = 两条规则取并集，与 [CommandGuard.check] 里的顺序一致。
 */
class ToolboxProtectionTest {

    private val protected = setOf("com.latools.app", "com.latools.privilege")

    /** 与 CommandGuard 的判定顺序一致：篡改规则 || 目标匹配。 */
    private fun isBlocked(command: String): Boolean =
        CommandPolicy.isSecurityTamper(command, protected) ||
            CommandPolicy.findTarget(command, protected) != null

    // ---------------------------------------------------------------- 卸载工具箱

    @Test
    fun `uninstalling the toolbox is blocked`() {
        assertTrue(isBlocked("pm uninstall com.latools.app"))
        assertTrue(isBlocked("pm uninstall --user 0 com.latools.app"))
        assertTrue(isBlocked("pm uninstall -k --user 0 com.latools.app"))
        assertTrue(isBlocked("cmd package uninstall com.latools.app"))
        // 引号包起来也要命中（真实脚本里很常见）
        assertTrue(isBlocked("pm uninstall 'com.latools.app'"))
        assertTrue(isBlocked("sh -c \"pm uninstall com.latools.app\""))
    }

    // ---------------------------------------------------------------- 冻结工具箱

    @Test
    fun `freezing or stopping the toolbox is blocked`() {
        assertTrue(isBlocked("pm disable-user com.latools.app"))
        assertTrue(isBlocked("pm disable com.latools.app"))
        assertTrue(isBlocked("pm suspend com.latools.app"))
        assertTrue(isBlocked("am force-stop com.latools.app"))
        assertTrue(isBlocked("am kill com.latools.app"))
        assertTrue(isBlocked("pm clear com.latools.app"))
        // 只停某个组件（MainActivity）也算冻结
        assertTrue(isBlocked("pm disable-user com.latools.app/com.latools.app.MainActivity"))
    }

    // ------------------------------------------------------------ 改工具箱的权限

    @Test
    fun `revoking or granting toolbox permissions is blocked`() {
        assertTrue(isBlocked("pm revoke com.latools.app android.permission.POST_NOTIFICATIONS"))
        assertTrue(isBlocked("pm grant com.latools.app android.permission.READ_SMS"))
        assertTrue(isBlocked("pm set-permission-flags com.latools.app android.permission.CAMERA user-set"))
        assertTrue(isBlocked("pm reset-permissions"))
    }

    @Test
    fun `changing toolbox appops and background policy is blocked`() {
        assertTrue(isBlocked("appops set com.latools.app RUN_ANY_IN_BACKGROUND ignore"))
        assertTrue(isBlocked("cmd appops set com.latools.app RUN_IN_BACKGROUND deny"))
        // 踢出省电白名单 = 让它更容易被系统冻结
        assertTrue(isBlocked("cmd deviceidle whitelist -com.latools.app"))
    }

    @Test
    fun `removing toolbox accessibility or notification access is blocked`() {
        // 这两条命令里**没有我们的包名**，是把我们的服务从列表里"省略"掉 ——
        // 必须靠敏感设置键那条规则兜住。
        assertTrue(isBlocked("settings put secure enabled_accessibility_services com.other.svc"))
        assertTrue(isBlocked("settings put secure accessibility_enabled 0"))
        assertTrue(isBlocked("settings delete secure enabled_notification_listeners"))
    }

    // ------------------------------------------------------ 动提权模块（工具箱的依赖）

    @Test
    fun `uninstalling or stopping the privilege module is blocked`() {
        assertTrue(isBlocked("pm uninstall com.latools.privilege"))
        assertTrue(isBlocked("pm disable-user com.latools.privilege"))
        assertTrue(isBlocked("am force-stop com.latools.privilege"))
        // 撤掉模块的设备所有者身份 = 让工具箱的防卸载等保护失效
        assertTrue(isBlocked("dpm remove-active-admin com.latools.privilege/.receiver.PrivilegeDeviceAdminReceiver"))
    }

    /**
     * 无差别影响**所有应用**的命令：不点名我们，但把我们一起改掉，所以必须拦。
     *
     * 这一类是用户特别要求的 —— 攻击者不需要知道我们的包名，也能靠这些命令让
     * 工具箱失去权限、失效、或被别的设备所有者接管。
     */
    @Test
    fun `commands that affect every app are blocked without naming us`() {
        // 重置全体应用的运行时权限
        assertTrue(isBlocked("pm reset-permissions"))
        assertTrue(isBlocked("cmd package reset-permissions"))

        // 抢占 / 改写设备所有者与设备管理员（全体应用的策略都会被改写）
        assertTrue(isBlocked("dpm set-device-owner com.evil/.Admin"))
        assertTrue(isBlocked("dpm set-profile-owner com.evil/.Admin"))
        assertTrue(isBlocked("dpm set-active-admin com.evil/.Admin"))
        assertTrue(isBlocked("dpm remove-active-admin com.evil/.Admin"))

        // 直接调任意系统服务 = 绕过所有公开 API
        assertTrue(isBlocked("service call activity 1"))

        // 改全体应用的运行环境
        assertTrue(isBlocked("settings put global always_finish_activities 1"))
        assertTrue(isBlocked("settings put global activity_manager_constants max_cached_processes=0"))
        assertTrue(isBlocked("settings put global package_verifier_enable 0"))
        assertTrue(isBlocked("settings put global adb_enabled 0"))
    }

    /**
     * 但**不能**连正常的全局设置也拦掉。
     *
     * 美化工具改动画速度、分辨率工具改 wm size、自动点击用 input —— 这些都很常见，
     * 拦了就是又一次"通道没用"。
     */
    @Test
    fun `normal global settings and reads are not blocked`() {
        // 读全局设置永远放行
        assertTrue(!isBlocked("settings get global always_finish_activities"))
        assertTrue(!isBlocked("settings get global adb_enabled"))
        // 美化 / 分辨率 / 字体类正常工具
        assertTrue(!isBlocked("settings put global window_animation_scale 0.5"))
        assertTrue(!isBlocked("settings put global transition_animation_scale 0.5"))
        assertTrue(!isBlocked("wm size 1080x1920"))
        assertTrue(!isBlocked("settings put system font_scale 1.1"))
        // 打开安全项不算攻击
        assertTrue(!isBlocked("settings put global package_verifier_enable 1"))
    }

    // ---------------------------------------------------------------- 不该误伤

    @Test
    fun `managing other apps is not blocked`() {
        assertTrue(!isBlocked("pm uninstall com.other.tool"))
        assertTrue(!isBlocked("pm disable-user com.other.tool"))
        assertTrue(!isBlocked("pm grant com.other.ime android.permission.CAMERA"))
        assertTrue(!isBlocked("am force-stop com.other.tool"))
        // 名字相近但不同的包不能被当成命中
        assertTrue(!isBlocked("pm uninstall com.latools.app2"))
        assertTrue(!isBlocked("am force-stop com.latools.app.fake"))
    }
}
