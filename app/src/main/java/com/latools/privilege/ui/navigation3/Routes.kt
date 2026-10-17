package com.latools.privilege.ui.navigation3

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import com.latools.privilege.ui.screen.flash.FlashIt
import com.latools.privilege.ui.util.FlashItSerializer
import top.yukonga.miuix.kmp.nav.core.NavKey

/**
 * Type-safe navigation keys for miuix-nav.
 * Each destination is a NavKey (data object/data class) and can be saved/restored in the back stack.
 */
@Serializable
sealed interface Route : NavKey, Parcelable {
    @Parcelize
    @Serializable
    data object Main : Route

    @Parcelize
    @Serializable
    data object Home : Route

    @Parcelize
    @Serializable
    data object SuperUser : Route

    @Parcelize
    @Serializable
    data object Module : Route


    @Parcelize
    @Serializable
    data object Settings : Route

    @Parcelize
    @Serializable
    data object About : Route

    @Parcelize
    @Serializable
    data object ColorPalette : Route

    /**
     * 运行日志（命令审计 + 看护日志）。
     *
     * 隐藏入口：设置 → 关于 → 连点版本号 7 次。解锁后「关于」页会出现入口行。
     * 之所以要藏：日志里写着"哪个包用什么命令执行过特权操作"，
     * 既是敏感信息，也容易被误当成普通页面去点。
     */
    @Parcelize
    @Serializable
    data object Logs : Route

    @Parcelize
    @Serializable
    data class AppProfile(val uid: Int) : Route

    @Parcelize
    @Serializable
    data object Install : Route

    /*
     * 这里原先还有 ModuleRepo / ModuleRepoDetail 两个路由（在线插件市场）。
     *
     * 已删除，原因有两条：
     *   1. 它连的是 **modules.kernelsu.org** —— KernelSU 的官方市场。本模块只走
     *      Shizuku / Dhizuku，不该依赖别人的服务器，更不该把"装什么插件"的入口
     *      指向一个我们管不了、随时可能变格式或下线的地方；
     *   2. AxManager 并没有对应的在线端点（代码里搜不到），所以那个市场里的条目
     *      本来就装不进 AxManager 的插件目录，功能上也是错配的。
     *
     * 插件仍然可以**从本地文件安装**（AxModuleManager.install 支持本地 zip），
     * 所以这个入口的删除不影响可用性。
     */

    @Parcelize
    @Serializable
    data class Flash(@Serializable(with = FlashItSerializer::class) val flashIt: FlashIt) : Route

    @Parcelize
    @Serializable
    data class ExecuteModuleAction(val moduleId: String, val fromShortcut: Boolean = false) : Route
}
