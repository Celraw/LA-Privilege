package com.latools.privilege.ui.util

import android.os.Build

/**
 * 悬浮底栏的系统版本支持判定。
 *
 * ## 为什么要显式降级
 *
 * 悬浮底栏的绘制链用到 miuix 的 RuntimeShader 模糊、`Modifier.dropShadow` 与
 * `graphicsLayer` 组合，最低需要 **Android 13（API 33）**。在 Android 12 及以下
 * 一旦打开就会在组合阶段抛异常 —— 而开关已经落盘，于是**每次启动都崩**，
 * 连设置页都进不去。更糟的是设备所有者（DO）模式下应用不能卸载，
 * 用户会直接"报废"。
 *
 * 所以这里做两层保护：
 *   1. 读写开关时夹一层版本判断（低版本永远读成"关"、写也写不进"开"）；
 *   2. [com.latools.privilege.PrivilegeApplication] 启动时把历史遗留的"开"强制清掉，
 *      让已经崩死的用户下一次启动就能进来。
 */
object FloatingBarSupport {
    const val MIN_API: Int = Build.VERSION_CODES.TIRAMISU

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_API
}