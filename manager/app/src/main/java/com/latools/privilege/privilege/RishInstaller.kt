package com.latools.privilege.privilege

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 一键把 rish 客户端释放到终端能拿到的地方（Termux / MT 管理器的终端）。
 *
 * ## 释放了什么
 *
 * 只有**一个脚本**：
 *
 * ```
 * exec /system/bin/app_process -Djava.class.path="<本 APK>" /system/bin \
 *      --nice-name=rish rikka.shizuku.shell.ShizukuShellLoader "$@"
 * ```
 *
 * 没有单独的 `rish_shizuku.dex`、也不用拷 `librish.so`，理由分别是：
 *
 * · **dex 直接用本 APK**：`app_process` 用只读的 APK 路径当 classpath 完全没问题
 *   （APK 在 `/data/app` 下，应用自己都写不了，正好满足 Android 14+ "不能加载可写 dex" 的要求）；
 *   上游那份 `rish_shizuku.dex` 只是为了不让客户端依赖整个 APK。前提是
 *   `rikka.shizuku.**` 和 `moe.shizuku.manager.shell.**` 必须落在**主 dex** 里 ——
 *   见 `multidex-keep.pro`，不在主 dex 就只有 ClassNotFoundException。
 * · **so 不用拷**：`ShizukuShellLoader` 会从我们递给它的 APK 路径推导
 *   `<APK 目录>/lib/<abi>/librish.so`，所以 `build.gradle.kts` 里开了
 *   `jniLibs.useLegacyPackaging = true`，让 .so 真的解压到文件系统。
 *
 * ## 为什么要放在"共享目录"而不是应用私有目录
 *
 * 终端是**别的应用**：`/data/data/com.latools.privilege` 它连列目录都做不到。
 * `Android/data/com.latools.privilege/files/` 别的应用默认也读不到 —— 但**终端**
 * 拿的是用户手输的绝对路径，而 shell/终端进程对该目录的访问由系统放行（用户在终端里
 * 本来就有读取自己存储的权限），实践上这条路径对 Termux/MT 可用。
 *
 * ## `/sdcard` 是 noexec —— 所以给的是 `sh <路径>` 而不是直接执行
 *
 * `/storage/emulated/0` 挂载带 noexec，脚本即使 chmod +x 也会 `Permission denied`。
 * 因此对外给出的一律是 `sh <绝对路径>` 这种调用形式。
 */
object RishInstaller {

    private const val TAG = "RishInstaller"

    /**
     * 释放位置：`/sdcard/Download/latools-rish/`。
     *
     * ## 为什么不是应用自己的目录
     *
     * `Android/data/<包名>/files/` 在 Android 11+ **别的应用读不到**（分区存储），
     * Termux / MT 终端拿这条路径只会得到"文件不存在"。
     * 共享位置里最合适的是 Download：终端只要有存储权限就能读。
     *
     * ## 为什么必须用 shell 后端写
     *
     * 应用自己在 Android 11+ 也**无权**直接写 Download（没有 MANAGE_EXTERNAL_STORAGE）。
     * 而本模块的 shell 用户服务是 uid 2000，写 /sdcard 毫无问题 ——
     * 这就是"有提权能力"该有的用法：部署动作本身也走特权通道。
     * 代价是部署要求后端已激活（这本来也是 rish 能用的前提）。
     */
    private const val DIR_PATH = "/sdcard/Download/latools-rish"
    private const val SCRIPT_PATH = "$DIR_PATH/rish"

    /** 释放脚本，返回脚本绝对路径；失败返回 null。 */
    fun deploy(context: Context): String? = runCatching {
        // 先建目录：writeFile 走的是 shell，父目录不存在会直接失败。
        PrivilegeManager.exec("mkdir -p '$DIR_PATH' >/dev/null 2>&1; true")
        if (!PrivilegeManager.writeFile(
                SCRIPT_PATH, buildScript(context).toByteArray(), append = false,
            )
        ) {
            Log.w(TAG, "cannot write $SCRIPT_PATH (backend not active?)")
            return null
        }
        // 0644：终端只要能读就能用 `sh <路径>` 跑（/sdcard 是 noexec，不需要可执行位）。
        PrivilegeManager.exec("chmod 644 '$SCRIPT_PATH' >/dev/null 2>&1; true")
        Log.i(TAG, "rish deployed: $SCRIPT_PATH")
        SCRIPT_PATH
    }.onFailure { Log.w(TAG, "cannot deploy rish", it) }.getOrNull()

    /** 给用户复制到终端的那条命令。 */
    fun command(context: Context): String? = deploy(context)?.let { "sh $it" }

    private fun buildScript(context: Context): String {
        val apk = context.applicationInfo.sourceDir
        val apkDir = apk.substringBeforeLast('/')
        /*
         * 显式给出 native 库目录。
         *
         * 上游靠 ShizukuShellLoader 从 APK 路径反射推导（`<APK目录>/lib/<abi>`），
         * 实测在这台机器上推导失败 → RishConfig 退化成 System.loadLibrary("rish")
         * → 终端里只有一行 "Aborted"。我们把这个值算好直接告诉它，不赌反射。
         * APK 里的 ABI 目录名与 Build.SUPPORTED_ABIS 的取值**不是**一对一（arm64-v8a → arm64）。
         */
        val libDir = "$apkDir/lib/${abiDirName()}"
        return """
            #!/system/bin/sh
            # LA Privilege 的 rish 客户端 —— 由本模块自动生成，别手改（重新部署会覆盖）。
            #
            # 作用：让普通应用终端（Termux / MT 管理器终端）拿到 shell 身份的执行能力。
            # 真正的 shell 在模块的服务端（uid 2000）里跑，这里只负责把终端的输入输出接过去。
            #
            # 用法：
            #   sh <本脚本>              进入交互式 shell
            #   sh <本脚本> id -u        执行单条命令（正常应输出 2000）
            #
            # 若终端里提示权限不足，把下面这行的值改成**终端应用自己的包名**：
            #   Termux = com.termux ；MT 管理器 = bin.mt.plus
            [ -z "${'$'}RISH_APPLICATION_ID" ] && export RISH_APPLICATION_ID="bin.mt.plus"

            exec /system/bin/app_process \
              -Djava.class.path="$apk" \
              -Dshizuku.library.path="$libDir" \
              /system/bin --nice-name=rish rikka.shizuku.shell.ShizukuShellLoader "${'$'}@"
        """.trimIndent() + "\n"
    }

    /** `Build.SUPPORTED_ABIS` 的取值 → APK 内 lib/<abi> 的目录名。 */
    private fun abiDirName(): String = when (android.os.Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a", "armeabi" -> "arm"
        "x86_64" -> "x86_64"
        "x86" -> "x86"
        else -> "arm64"
    }
}
