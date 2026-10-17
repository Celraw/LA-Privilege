package com.latools.privilege.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「完全信任」豁免判定的回归测试。
 *
 * ## 这个测试对应一次真实故障
 *
 * 真机日志（Redmi / Android 17，模块 uid 10399）：
 * ```
 * W CommandGuard: Privilege Denial: 命令被拦截：不允许通过本模块修改受保护应用的安全设置
 *   （调用方 com.latools.app） cmd=sh -c settings put secure accessibility_enabled 1
 * I CommandAudit: uid=10399 | com.latools.app | BLOCKED(tamper)
 * ```
 *
 * **工具箱调用模块去开自己的无障碍服务，被模块自己的守卫拦下了。**
 * 原因是豁免集合只算了"同签名家族 + 模块自己"：工具箱被登记成"受保护对象"，
 * 却没被登记成"被信任的调用方"。
 *
 * 所以这里把三条放行来源全部钉住 —— 任何一条退化，都会让自家功能再次不可用。
 */
class TrustPolicyTest {

    private val toolbox = "com.latools.app"
    private val module = "com.latools.privilege"
    private val family = "com.latools.somethingelse"

    // ------------------------------------------------ 同签名家族必须放行

    @Test
    fun `family caller is fully trusted`() {
        assertTrue(
            TrustPolicy.isFullyTrusted(
                callerPackage = family,
                exemptCallers = setOf(module, family),
                trustedPackages = emptySet(),
            ),
        )
    }

    @Test
    fun `module itself is fully trusted`() {
        assertTrue(
            TrustPolicy.isFullyTrusted(
                callerPackage = module,
                exemptCallers = setOf(module),
                trustedPackages = emptySet(),
            ),
        )
    }

    // ------------------------------------------------ 工具箱（真机故障的主体）

    @Test
    fun `toolbox in exempt set is fully trusted - the real device regression`() {
        // init() 里 extraProtected（工具箱）现在会并进 exemptCallers。
        assertTrue(
            TrustPolicy.isFullyTrusted(
                callerPackage = toolbox,
                exemptCallers = setOf(module, toolbox),
                trustedPackages = emptySet(),
            ),
        )
    }

    @Test
    fun `toolbox marked trusted by user is fully trusted`() {
        // 走"完全信任"名单这条路也必须放行，不能只认 exempt。
        assertTrue(
            TrustPolicy.isFullyTrusted(
                callerPackage = toolbox,
                exemptCallers = setOf(module),
                trustedPackages = setOf(toolbox),
            ),
        )
    }

    // ------------------------------------------------ 第三方：默认从严

    @Test
    fun `third party app is not trusted by default`() {
        assertFalse(
            TrustPolicy.isFullyTrusted(
                callerPackage = "com.example.evil",
                exemptCallers = setOf(module, family, toolbox),
                trustedPackages = emptySet(),
            ),
        )
    }

    @Test
    fun `third party becomes trusted only after the user grants it`() {
        assertFalse(
            TrustPolicy.isFullyTrusted(
                callerPackage = "com.example.tool",
                exemptCallers = setOf(module),
                trustedPackages = emptySet(),
            ),
        )
        assertTrue(
            TrustPolicy.isFullyTrusted(
                callerPackage = "com.example.tool",
                exemptCallers = setOf(module),
                trustedPackages = setOf("com.example.tool"),
            ),
        )
    }

    /**
     * 用户手动关掉某个家族应用的「完全信任」之后，它必须重新受拦截约束。
     *
     * 这一条防的是"关不掉的开关"：如果 exemptCallers 里还留着它，
     * 用户的关闭操作就形同虚设 —— 那是比"默认信任"更严重的问题。
     */
    @Test
    fun `revoking trust on a family app makes it subject to interception again`() {
        assertFalse(
            TrustPolicy.isFullyTrusted(
                callerPackage = family,
                // 用户已把它从家族豁免里摘掉（应用详情页关掉完全信任）
                exemptCallers = setOf(module),
                trustedPackages = emptySet(),
            ),
        )
    }

    // ------------------------------------------------ 归因失败时保守

    @Test
    fun `unknown caller is not trusted`() {
        // uid 2000/1000 转发的命令解析不出包名，必须按未信任处理（保守方向）。
        assertFalse(TrustPolicy.isFullyTrusted(null, setOf(module), setOf(toolbox)))
        assertFalse(TrustPolicy.isFullyTrusted("", setOf(module), setOf(toolbox)))
        assertFalse(TrustPolicy.isFullyTrusted("   ", setOf(module), setOf(toolbox)))
    }
}
