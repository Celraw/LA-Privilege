package com.latools.privilege.data.repository

/**
 * 本模块自己的设置存储接口。
 *
 * ## 关于被删掉的那批方法（历史说明）
 *
 * 这个接口继承自 KernelSU Manager，原先带着一整套**内核特性开关**：
 *
 *     su_compat（经典 su 兼容） / sulog（SU 日志） / adb_root（给 adbd root） /
 *     kernel_umount（卸载内核模块） / selinux_hide（向应用隐藏 SELinux 状态） /
 *     auto_jailbreak（越狱模式） / useSoftReboot 的 jailbreak 分支 …
 *
 * 它们在本模块里**全部没有实现可言**：本模块只走 Shizuku / Dhizuku，两个后端都在用户态，
 * 既没有内核模块、也没有 ksud 守护进程、更不碰 SELinux 策略。那些方法当时就只是
 * "把值存进 SharedPreferences 再读出来"，看起来像开关，实际不影响任何行为。
 *
 * 逐个核对后确认它们**零调用方**（只在接口、实现、PrivilegeApi 三者之间互相转发），
 * 因此整批删除 —— 留着的唯一后果是让读代码的人以为还有这些能力可以配。
 *
 * 现在这里只剩**真正被界面使用**的设置项：外观、手势、导航、模块列表显示、
 * 以及更新检查。
 *
 * ⚠️ `useSoftReboot` 也一并删了：它只管"装插件后用软重启还是硬重启"，
 *    而本模块装插件（AxManager 插件）**不需要重启**，那个选项本身就没有意义。
 */
interface SettingsRepository {
    var uiMode: String
    var checkUpdate: Boolean
    var checkModuleUpdate: Boolean
    var themeMode: Int
    var miuixMonet: Boolean
    var keyColor: Int
    var colorStyle: String
    var colorSpec: String
    var enablePredictiveBack: Boolean
    var enableSwipeDismiss: Boolean
    var pagerInterceptionMode: Int
    var enableBlur: Boolean
    var enableFloatingBottomBar: Boolean
    var enableFloatingBottomBarBlur: Boolean
    var enableNavigationBadge: Boolean
    var navigationRailExpanded: Boolean
    var pageScale: Float
    var moduleDescriptionMaxLines: Int
    var enableWebDebugging: Boolean
    var moduleSortEnabledFirst: Boolean
    var moduleSortActionFirst: Boolean
    // moduleRepoSortOrder 随在线插件市场一并移除（见 SettingsRepositoryImpl 里的注释）
    var superuserShowSystemApps: Boolean
    var superuserShowOnlyPrimaryUserApps: Boolean
    var superuserSortOption: Int
    val intentToken: String
}
