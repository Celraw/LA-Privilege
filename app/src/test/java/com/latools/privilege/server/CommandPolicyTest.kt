package com.latools.privilege.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 命令拦截判定的回归测试。
 *
 * ## 为什么这段必须有测试
 *
 * 这是"保护自己人不被别的应用杀掉"这条功能的**唯一判定逻辑**：
 *   · 漏判 → 攻击者用我们自己的特权把工具箱/模块强停，防护失效且没有任何提示；
 *   · 误判 → 正常工具被莫名其妙的 SecurityException 打断，用户随后会去关掉整个防护。
 *
 * 两个方向都是实际会发生、而且只在真机对抗场景里才暴露的问题。用纯函数 + 单测把
 * 常见的写法（引号、绝对路径、参数顺序、大小写、组件形式）全部钉住，
 * 后续改动词表或匹配规则时至少不会静默退化。
 */
class CommandPolicyTest {

    private val protected = setOf("com.latools.app", "com.latools.privilege")

    // ------------------------------------------------------------ 必须拦下

    @Test
    fun `plain force-stop on protected package`() {
        assertEquals("com.latools.app", CommandPolicy.findTarget("am force-stop com.latools.app", protected))
    }

    @Test
    fun `absolute path form`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("/system/bin/am force-stop com.latools.app", protected),
        )
    }

    @Test
    fun `extra arguments before the target`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am force-stop --user 0 com.latools.app", protected),
        )
    }

    @Test
    fun `single quoted target`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am force-stop 'com.latools.app'", protected),
        )
    }

    @Test
    fun `double quoted target`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am force-stop \"com.latools.app\"", protected),
        )
    }

    @Test
    fun `whole thing stuffed into one sh -c argument`() {
        // CommandGuard 把参数用空格拼起来之后再交给判定，所以实际看到的就是这一串。
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("sh -c am force-stop com.latools.app", protected),
        )
    }

    @Test
    fun `uppercase package is not a bypass`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am force-stop COM.LATOOLS.APP", protected),
        )
    }

    @Test
    fun `cmd activity force-stop`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("cmd activity force-stop com.latools.app", protected),
        )
    }

    @Test
    fun `pm disable-user`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("pm disable-user --user 0 com.latools.app", protected),
        )
    }

    @Test
    fun `pm uninstall`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("pm uninstall --user 0 com.latools.app", protected),
        )
    }

    @Test
    fun `pm clear wipes app data so it must be blocked too`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("pm clear com.latools.app", protected),
        )
    }

    @Test
    fun `am kill`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am kill com.latools.app", protected),
        )
    }

    @Test
    fun `kill by pidof`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("kill -9 \$(pidof com.latools.app)", protected),
        )
    }

    @Test
    fun `component form pkg slash activity`() {
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am force-stop com.latools.app/com.latools.app.MainActivity", protected),
        )
    }

    @Test
    fun `trailing semicolon and chained commands`() {
        assertEquals(
            "com.latools.privilege",
            CommandPolicy.findTarget("pm disable-user com.latools.privilege; reboot", protected),
        )
    }

    // ------------------------------------------------------------ 必须放行

    @Test
    fun `other packages are not our business`() {
        assertNull(CommandPolicy.findTarget("am force-stop com.other.app", protected))
    }

    @Test
    fun `read-only listing is never destructive`() {
        assertNull(CommandPolicy.findTarget("pm list packages", protected))
        assertNull(CommandPolicy.findTarget("pm list packages -d --user 0", protected))
        assertNull(CommandPolicy.findTarget("logcat -c", protected))
    }

    @Test
    fun `starting our own app must not be blocked`() {
        assertNull(CommandPolicy.findTarget("am start -n com.latools.app/.MainActivity", protected))
        assertNull(
            CommandPolicy.findTarget(
                "monkey -p com.latools.app -c android.intent.category.LAUNCHER 1",
                protected,
            ),
        )
    }

    @Test
    fun `a different package that merely starts with the protected name is not a match`() {
        // 这是最容易写错的一类：用 contains 匹配会把 com.latools.app2 当成 com.latools.app。
        // 误拦方向看起来"更安全"，但会让"加新的受保护包"变成一件危险的事。
        assertNull(CommandPolicy.findTarget("am force-stop com.latools.app2", protected))
        assertNull(CommandPolicy.findTarget("am force-stop com.latools.app.evil", protected))
        assertNull(CommandPolicy.findTarget("am force-stop evilcom.latools.app", protected))
    }

    // --------------------------------------------- base64 绕过（真机抓到的实际形态）

    @Test
    fun `base64 encoded force-stop is decoded and blocked`() {
        // 实测抓到的命令（mio.lock.kill，uid 10415）：
        //   sh -c sh -c "$(echo 'KGFTIGZvcmNlLXN0b3Ag…' | base64 -d …)"
        val payload = java.util.Base64.getEncoder()
            .encodeToString("am force-stop com.latools.app".toByteArray())
        val command = "sh -c sh -c \"\$(echo '$payload' | base64 -d)\""
        assertEquals("com.latools.app", CommandPolicy.findTarget(command, protected))
    }

    @Test
    fun `split payloads are joined before matching`() {
        val encoder = java.util.Base64.getEncoder()
        val first = encoder.encodeToString("am force-stop ".toByteArray())
        val second = encoder.encodeToString("com.latools.app".toByteArray())
        val command = "sh -c \"\$(echo '$first' | base64 -d)\$(echo '$second' | base64 -d)\""
        assertEquals("com.latools.app", CommandPolicy.findTarget(command, protected))
    }

    @Test
    fun `base64 of a harmless command is not blocked`() {
        val payload = java.util.Base64.getEncoder()
            .encodeToString("pm list packages".toByteArray())
        val command = "sh -c \"\$(echo '$payload' | base64 -d)\""
        assertNull(CommandPolicy.findTarget(command, protected))
    }

    @Test
    fun `plain commands are still matched without decoding`() {
        assertTrue(CommandPolicy.decodeBase64Payloads("pm list packages").isEmpty())
        assertEquals(
            "com.latools.app",
            CommandPolicy.findTarget("am force-stop com.latools.app", protected),
        )
    }

    // --------------------------------------- 安全状态篡改（最阴的一类：不出现我们的包名）

    @Test
    fun `disabling accessibility is tampering even without our package name`() {
        // 关无障碍 = 把我们的服务从列表里"删掉"，命令里根本没有我们的包名 ——
        // 这正是必须按意图而非按包名判定的原因。
        assertTrue(
            CommandPolicy.isSecurityTamper(
                "settings put secure enabled_accessibility_services com.other.svc"
            )
        )
        assertTrue(CommandPolicy.isSecurityTamper("settings put secure accessibility_enabled 0"))
        assertTrue(
            CommandPolicy.isSecurityTamper(
                "settings delete secure enabled_notification_listeners"
            )
        )
    }

    @Test
    fun `permission, appops and battery whitelist tampering is blocked`() {
        // 动词类规则要求**点名受保护包** —— 不点名就不算篡改（见下一条测试）。
        val protected = setOf("com.latools.app")
        assertTrue(CommandPolicy.isSecurityTamper("pm revoke com.latools.app android.permission.CAMERA", protected))
        assertTrue(CommandPolicy.isSecurityTamper("pm grant com.latools.app android.permission.CAMERA", protected))
        assertTrue(CommandPolicy.isSecurityTamper("appops set com.latools.app RUN_ANY_IN_BACKGROUND ignore", protected))
        assertTrue(CommandPolicy.isSecurityTamper("cmd deviceidle whitelist -com.latools.app", protected))
        assertTrue(CommandPolicy.isSecurityTamper("pm suspend com.latools.app", protected))
    }

    /**
     * 回归：**别的应用管理它自己**，不该被我们拦掉。
     *
     * 真机故障：本模块同时是 Shizuku 服务端，第三方 Shizuku 工具执行
     * `pm grant 自己的包 ...` / `appops set 自己的包 ...` 时被判成"篡改我们的安全状态"
     * 而拦死。规则已收窄为"动词类必须点名受保护包"。
     */
    @Test
    fun `other apps managing themselves is not our tampering`() {
        val protected = setOf("com.latools.app")
        assertFalse(CommandPolicy.isSecurityTamper("pm grant com.other.ime android.permission.WRITE_SECURE_SETTINGS", protected))
        assertFalse(CommandPolicy.isSecurityTamper("appops set com.other.tool RUN_ANY_IN_BACKGROUND allow", protected))
        assertFalse(CommandPolicy.isSecurityTamper("pm disable-user com.other.browser", protected))
        // 没有受保护集合时，动词类一律不算篡改
        assertFalse(CommandPolicy.isSecurityTamper("pm grant com.other.ime android.permission.CAMERA"))
    }

    @Test
    fun `harmless reads and unrelated settings are not tampering`() {
        assertFalse(CommandPolicy.isSecurityTamper("settings put system screen_brightness 120"))
        assertFalse(CommandPolicy.isSecurityTamper("settings get secure enabled_accessibility_services"))
        assertFalse(CommandPolicy.isSecurityTamper("pm list packages"))
        assertFalse(CommandPolicy.isSecurityTamper("dumpsys deviceidle whitelist +com.latools.app"))
        assertFalse(CommandPolicy.isSecurityTamper("sh -c getenforce"))
    }

    // ------------------------------------------------------------ 边界匹配本身

    @Test
    fun `containsPackage requires package boundaries`() {
        assertTrue(CommandPolicy.containsPackage("com.latools.app", "com.latools.app"))
        assertTrue(CommandPolicy.containsPackage("'com.latools.app'", "com.latools.app"))
        assertTrue(CommandPolicy.containsPackage("com.latools.app;", "com.latools.app"))
        assertTrue(CommandPolicy.containsPackage("com.latools.app/x.y", "com.latools.app"))

        assertFalse(CommandPolicy.containsPackage("com.latools.app2", "com.latools.app"))
        assertFalse(CommandPolicy.containsPackage("xcom.latools.app", "com.latools.app"))
        assertFalse(CommandPolicy.containsPackage("", "com.latools.app"))
        assertFalse(CommandPolicy.containsPackage("com.latools.app", ""))
    }

    @Test
    fun `destructive verbs are recognised regardless of case and spacing`() {
        assertTrue(CommandPolicy.isDestructive("AM FORCE-STOP x"))
        assertTrue(CommandPolicy.isDestructive("am  force  stop x"))
        assertTrue(CommandPolicy.isDestructive("pm disable-user x"))
        assertTrue(CommandPolicy.isDestructive("pm suspend x"))
        assertTrue(CommandPolicy.isDestructive("pm uninstall x"))
        assertFalse(CommandPolicy.isDestructive("getenforce"))
    }

    @Test
    fun `empty inputs are safe`() {
        assertNull(CommandPolicy.findTarget("", protected))
        assertNull(CommandPolicy.findTarget("am force-stop com.latools.app", emptySet()))
    }

    // ------------------------------------------------------------ 危险命令

    @Test
    fun `device owner changes are blocked`() {
        // shell（= ADB）真的能设置设备所有者 —— 这正是模块自己的激活方式。
        // 正常应用没有任何理由替用户改设备管理者，所以无条件拦。
        assertTrue(CommandPolicy.isDangerousCommand("dpm set-device-owner com.evil/.Admin"))
        assertTrue(CommandPolicy.isDangerousCommand("dpm remove-active-admin com.evil/.Admin"))
        assertTrue(CommandPolicy.isDangerousCommand("dpm set-active-admin com.evil/.Admin"))
        assertTrue(CommandPolicy.isDangerousCommand("dpm set-profile-owner com.evil/.Admin"))
    }

    @Test
    fun `installing packages silently is blocked including session install`() {
        assertTrue(CommandPolicy.isDangerousCommand("pm install /sdcard/evil.apk"))
        assertTrue(CommandPolicy.isDangerousCommand("cmd package install /sdcard/evil.apk"))
        // 会话式三件套：只检测 `pm install` 的实现会被它绕过
        assertTrue(CommandPolicy.isDangerousCommand("pm install-create -S 1024"))
        assertTrue(CommandPolicy.isDangerousCommand("pm install-write -S 1024 0 /sdcard/part"))
        assertTrue(CommandPolicy.isDangerousCommand("pm install-commit 0"))
        // 把已卸载的系统应用装回来 / 系统应用回退出厂版本
        assertTrue(CommandPolicy.isDangerousCommand("cmd package install-existing com.android.chrome"))
        assertTrue(CommandPolicy.isDangerousCommand("pm uninstall-system-updates com.android.chrome"))
    }

    @Test
    fun `disabling install verification, adb, mock location and vpn hijack are blocked`() {
        assertTrue(CommandPolicy.isDangerousCommand("settings put global package_verifier_enable 0"))
        assertTrue(CommandPolicy.isDangerousCommand("settings put global verifier_verify_adb_installs 0"))
        assertTrue(CommandPolicy.isDangerousCommand("settings put global adb_enabled 0"))
        assertTrue(CommandPolicy.isDangerousCommand("settings put global development_settings_enabled 0"))
        assertTrue(CommandPolicy.isDangerousCommand("settings put secure mock_location com.evil"))
        assertTrue(CommandPolicy.isDangerousCommand("settings put secure always_on_vpn_app com.evil"))
    }

    @Test
    fun `normal shell commands are not dangerous`() {
        // 读设置无害，排查工具经常这么做
        assertFalse(CommandPolicy.isDangerousCommand("settings get secure mock_location"))
        assertFalse(CommandPolicy.isDangerousCommand("settings get global adb_enabled"))
        // 把安全项**改回**正确值不算攻击
        assertFalse(CommandPolicy.isDangerousCommand("settings put global package_verifier_enable 1"))
        // 普通应用管理动作 —— 应用管理器要用，不能拦
        assertFalse(CommandPolicy.isDangerousCommand("pm uninstall com.other.tool"))
        assertFalse(CommandPolicy.isDangerousCommand("pm grant com.other.ime android.permission.CAMERA"))
        assertFalse(CommandPolicy.isDangerousCommand("am force-stop com.other.tool"))
        // 只读
        assertFalse(CommandPolicy.isDangerousCommand("pm list packages"))
        assertFalse(CommandPolicy.isDangerousCommand("dumpsys package com.android.systemui"))
        assertFalse(CommandPolicy.isDangerousCommand("getenforce"))
    }

    /**
     * 回归：root 专属的命令**不该**出现在危险名单里。
     *
     * 本模块的常规后端是 ADB shell(uid 2000)，这些命令它必然 permission denied。
     * 第一版把它们收进去了，属于"拦了也白拦，只会给合法探测塞看不懂的异常"。
     */
    @Test
    fun `root only commands are not treated as dangerous`() {
        assertFalse(CommandPolicy.isDangerousCommand("dd if=/sdcard/x.img of=/dev/block/by-name/boot"))
        assertFalse(CommandPolicy.isDangerousCommand("mkfs.ext4 /dev/block/by-name/userdata"))
        assertFalse(CommandPolicy.isDangerousCommand("mount -o remount,rw /system"))
        assertFalse(CommandPolicy.isDangerousCommand("rm -rf /system/app"))
        assertFalse(CommandPolicy.isDangerousCommand("setenforce 0"))
    }

    // ------------------------------------------------ 冻结系统应用（按设备名单）

    @Test
    fun `freezing a system app is blocked`() {
        val systemApps = setOf("com.android.systemui", "com.android.settings")
        assertEquals(
            "com.android.systemui",
            CommandPolicy.findSystemAppTarget("pm disable-user com.android.systemui", systemApps),
        )
        assertEquals(
            "com.android.settings",
            CommandPolicy.findSystemAppTarget("pm suspend com.android.settings", systemApps),
        )
        assertEquals(
            "com.android.systemui",
            CommandPolicy.findSystemAppTarget("am force-stop com.android.systemui", systemApps),
        )
    }

    @Test
    fun `freezing a normal app or merely reading system apps is allowed`() {
        val systemApps = setOf("com.android.systemui")
        // 普通应用不归这条规则管（由受保护名单决定）
        assertNull(CommandPolicy.findSystemAppTarget("pm disable-user com.other.tool", systemApps))
        // 只读不算冻结
        assertNull(CommandPolicy.findSystemAppTarget("pm list packages com.android.systemui", systemApps))
        assertNull(CommandPolicy.findSystemAppTarget("dumpsys package com.android.systemui", systemApps))
        // 名单为空时不做判定（方向：少拦，避免把所有应用拦死）
        assertNull(CommandPolicy.findSystemAppTarget("pm disable-user com.android.systemui", emptySet()))
    }
}
