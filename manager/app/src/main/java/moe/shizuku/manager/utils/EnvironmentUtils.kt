package moe.shizuku.manager.utils

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.SystemProperties
import java.io.File

object EnvironmentUtils {

    @JvmStatic
    fun isWatch(context: Context): Boolean {
        return (context.getSystemService(UiModeManager::class.java).currentModeType
                == Configuration.UI_MODE_TYPE_WATCH)
    }

    /**
     * 设备上是否存在可用的 root（由 Magisk / KernelSU 等外部管理器提供）。
     *
     * ## 为什么不只查 PATH
     *
     * 原实现只看 `PATH` 里有没有 `su`。在 App 进程里这不靠谱：
     *   · App 的 `PATH` 由 zygote 决定，很多机型上并不包含 root 管理器
     *     放置 `su` 的目录（Magisk 在 `/debug_ramdisk`，KernelSU 在
     *     `/data/adb/ksu/bin`），于是**明明有 root 却检测不到**；
     *   · 反过来，某些自定义 ROM 的 `PATH` 里有 `su` 但实际调不通。
     *
     * 所以这里同时检查各管理器把 su 放在**已知固定路径**的情况，
     * 并保留 PATH 查找作为兜底。只判断"文件存在"，**不去执行 su** ——
     * 执行会立刻弹 root 授权框，那应该在用户真正点「激活」时才发生。
     */
    fun isRooted(): Boolean {
        // 各家 root 管理器的 su 落点（按常见程度排序）
        val knownPaths = listOf(
            "/system/bin/su",          // 传统 SuperSU / 系统自带
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",       // Magisk（较新版本）
            "/data/adb/ksu/bin/su",    // KernelSU
            "/data/adb/ap/bin/su",     // APatch
        )
        if (knownPaths.any { runCatching { File(it).exists() }.getOrDefault(false) }) return true

        // 兜底：PATH 里找 su（原逻辑）
        return System.getenv("PATH")
            .orEmpty()
            .split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .any { runCatching { File("$it/su").exists() }.getOrDefault(false) }
    }

    /**
     * 当前 root 是由哪个管理器提供的 —— 仅用于界面文案，取不到就返回 null。
     *
     * 为什么要显示：用户看到"通过 Magisk 激活"和"通过 KernelSU 激活"时，
     * 能立刻确认走的是他熟悉的那套；
     * 而只写"Root"会让用 APatch 的人怀疑是不是没识别到自己的管理器。
     */
    fun rootManagerName(): String? {
        fun exists(path: String) = runCatching { File(path).exists() }.getOrDefault(false)
        return when {
            exists("/data/adb/ksu/bin/su") -> "KernelSU"
            exists("/data/adb/ap/bin/su") -> "APatch"
            exists("/debug_ramdisk/su") || exists("/data/adb/magisk/magisk") -> "Magisk"
            exists("/system/bin/su") || exists("/system/xbin/su") || exists("/sbin/su") -> null
            else -> null
        }
    }

    fun getAdbTcpPort(): Int {
        var port = SystemProperties.getInt("service.adb.tcp.port", -1)
        if (port == -1) port = SystemProperties.getInt("persist.adb.tcp.port", -1)
        return port
    }
}
