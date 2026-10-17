package com.latools.privilege.ui.screen.home

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.core.content.pm.PackageInfoCompat

@Immutable
data class ManagerVersion(
    val versionName: String,
    val versionCode: Long
)

/**
 * 首页信息卡要展示的系统信息。
 *
 * 这里**故意没有内核版本字段**：模块只走 Shizuku / Dhizuku，两个后端都是用户态
 * （adb shell / device owner），换内核、刷不刷 GKI 都不改变任何行为。展示内核版本
 * 只会让用户误以为还要配一个内核模块 —— 那正是本次要去掉的 KernelSU 残留概念。
 *
 * 字段全部给了默认值，好让 [com.latools.privilege.ui.viewmodel.HomeViewModel]
 * 能先给一个"空"的初始状态，真实的（要走 PackageManager / 文件系统的）取值
 * 留在 IO 线程里做，避免 ViewModel 构造时在主线程上取数据。
 */
@Immutable
data class SystemInfo(
    val managerVersion: String = "",
    val deviceModel: String = "",
    val fingerprint: String = "",
    val selinuxStatus: String = "",
    val seccompStatus: Int = -1
)

fun getManagerVersion(context: Context): ManagerVersion {
    val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)!!
    val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)
    return ManagerVersion(
        versionName = packageInfo.versionName!!,
        versionCode = versionCode
    )
}
