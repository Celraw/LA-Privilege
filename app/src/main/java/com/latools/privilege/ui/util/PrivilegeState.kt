package com.latools.privilege.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.PrivilegeStatus

/**
 * 可观测的权限状态 / "是否完整可用"。
 *
 * ## 为什么需要这个文件（修的是一个真实故障）
 *
 * 界面原先到处直接调 `PrivilegeApi.isFullFeatured()`，而它内部是
 * `PrivilegeManager.status.value` —— **读的是 StateFlow 的当前值，不是可观测状态**。
 * Compose 无法订阅这种读法，于是：
 *
 * ```
 * @Composable fun BottomBar() {
 *     val fullFeatured = PrivilegeApi.isFullFeatured()   // 首次组合时可能是 false
 *     if (!fullFeatured) return                          // ← 直接返回
 *     ...
 * }
 * ```
 *
 * 首次组合发生在权限管理器还没 refresh 完的时刻，`fullFeatured` 读到 false，
 * 函数随即 `return` —— 此时它**没有订阅任何状态**，之后状态变成"已连接"
 * 也不会触发重组，于是底部导航**永远不出现**。
 *
 * 用户看到的现象就是：只有 Shizuku、没有 Dhizuku 时，除了首页之外的
 * 另外 3 个页面进不去（导航栏根本没渲染出来）。
 *
 * 修法：改成从 StateFlow 收集（[collectAsStateWithLifecycle]），
 * 这样状态一变界面就会重组；同时首次组合时若还没连上，主动 refresh 一次，
 * 不必等别的页面把它带起来。
 *
 * ⚠️ 新增界面代码请用这里的 `rememberIsFullFeatured()`，
 *    不要再直接读 `PrivilegeApi.isFullFeatured()`。
 */
@Composable
fun rememberPrivilegeStatus(): PrivilegeStatus {
    val status by PrivilegeManager.status.collectAsStateWithLifecycle()

    /*
     * 首次组合时补一次刷新。
     *
     * 应用启动时 backend 的 binder 回调可能还没回来，此时 status 仍是
     * 默认值（未连接）。只订阅不主动刷新的话，界面会一直停在"未连接"，
     * 直到用户碰巧进了某个会触发刷新的页面。
     */
    LaunchedEffect(Unit) {
        if (!PrivilegeManager.status.value.connected) {
            runCatching { PrivilegeManager.refresh() }
        }
    }

    return status
}

/**
 * 特权功能是否完整可用（任意后端已连接）。
 *
 * 底部导航 / 导航栏 / 启动预加载都以它为准。
 */
@Composable
fun rememberIsFullFeatured(): Boolean = rememberPrivilegeStatus().connected
