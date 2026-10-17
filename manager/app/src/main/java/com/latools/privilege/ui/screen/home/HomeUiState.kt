package com.latools.privilege.ui.screen.home

import androidx.compose.runtime.Immutable
import com.latools.privilege.privilege.PrivilegeBackend

/**
 * 首页 = **授权总览**。
 *
 * ## 为什么这里再也没有 ksuVersion / GKI / LKM 这些字段
 *
 * 首页原先照着 KernelSU Manager 的样子，用 `ksuVersion != null` 当"激活成功"的唯一
 * 判据，再顺手显示内核版本、LKM 更新、越狱模式…… 但本模块只走 Shizuku / Dhizuku：
 * 两个后端都在用户态，**没有任何东西跑在内核里**。所以那套字段不是"暂时用不上"，
 * 而是描述了不存在的机制 —— 留着它们，界面就会一直问一个没有答案的问题
 * （"内核版本够不够"），用户也永远搞不清到底该激活什么。
 *
 * 现在状态的唯一来源是 [com.latools.privilege.privilege.PrivilegeStatus]：哪个后端
 * 真的连上了（[activeBackend]）、它以什么身份执行（[backendUid]）、以及有多少应用
 * 已经拿到授权（[grantedAppCount]）。
 */
@Immutable
data class HomeUiState(
    /** 当前真正可用的后端；[PrivilegeBackend.NONE] 表示还没连上任何一方。 */
    val activeBackend: PrivilegeBackend = PrivilegeBackend.NONE,
    /** 该后端执行命令时使用的身份（Shizuku 通常是 2000，Dhizuku 是设备所有者）。 */
    val backendUid: Int = -1,
    /** 后端自报的版本号，拿不到就是 null。 */
    val backendVersion: String? = null,

    // 下面五个是"为什么还没连上"的判据 —— 引导文案必须据此区分
    // "没装"、"装了但没启动"、"启动了但没授权"，三者的下一步动作完全不同。
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val dhizukuAvailable: Boolean = false,
    val dhizukuGranted: Boolean = false,

    /** 已经拿到授权的应用数量（总览的核心数字）。 */
    val grantedAppCount: Int = 0,

    /**
     * 看护是否在跑。
     *
     * 模块自己有两层看护：应用内双进程互拉（KeepAliveGuardService）和 uid 2000 的
     * shell 看护（KeepAliveManager）。这里报的是**后者**有没有被下发成功 ——
     * 只有它扛得住真正的 `am force-stop`，所以它才是"看护真的在保护我"的证据。
     */
    val keepAliveRunning: Boolean = false,

    val systemInfo: SystemInfo = SystemInfo(),
) {
    /** 某个后端已经就绪，可以执行命令。 */
    val connected: Boolean get() = activeBackend != PrivilegeBackend.NONE

    /** 设备上至少存在一个权限提供方（装没装 Shizuku / 有没有 device owner）。 */
    val hasAnyProvider: Boolean get() = shizukuInstalled || dhizukuAvailable
}

@Immutable
data class HomeActions(
    /**
     * 点状态卡 / 引导行：进入激活页（Shizuku 授权、无线调试激活、device owner）。
     *
     * 这里**只有一个动作**是刻意的。原先还有 `onOpenUrl`，被"支持我们(捐赠)"和
     * "学习 KernelSU"两张外链卡用着；那两张卡属于 KernelSU 的概念，本次一并删除，
     * 于是 `onOpenUrl` 也就没有任何调用方了 —— 留着一个永远不被触发的动作，
     * 只会让下一个读代码的人以为首页还能往外跳。
     */
    val onInstallClick: () -> Unit,
)
