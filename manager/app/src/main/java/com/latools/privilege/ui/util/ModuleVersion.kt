package com.latools.privilege.ui.util

/**
 * 版本号规范化 —— 把插件作者写进 `module.prop` 的版本字符串清理成可安全比较的形式。
 *
 * ## 为什么要单独一个文件
 *
 * 这两个函数原先住在 `ui/util/module/ModuleRepoApi.kt` 里，而那个文件是**在线插件市场**
 * 专用的（只连 `modules.kernelsu.org`）。市场移除后整包文件被删，但
 * `sanitizeVersionString` 其实**不是市场专用的** ——
 * `data/repository/ModuleRepositoryImpl.kt` 用它来比较"本地插件版本 vs 更新清单里的版本"，
 * 那是 AxManager 插件的常规更新检查路径。
 *
 * 删市场时把它一起删掉，直接导致编译失败（`Unresolved reference: sanitizeVersionString`）。
 * 所以把它挪到这里：与市场解耦，谁需要都能用。
 *
 * `stripTicks` 同理保留 —— 有些作者会把版本号写成 `` `1.2.3` `` 这种带反引号的形式。
 */
object ModuleVersion {

    /**
     * 把版本字符串里**不适合参与比较**的字符换成下划线。
     *
     * 保留字母、数字、点、连字符、下划线；其余（空格、加号、中文、emoji 等）一律替换。
     * 目的不是"好看"，而是让 `versionCode` 与版本串能稳定配对：
     * 带空格或 `+` 的版本串在不同 ROM/下载源之间常有细微差异，
     * 直接作比较会出现"同一版本被反复判定为有新更新"。
     */
    fun sanitize(version: String): String =
        version.replace(Regex("[^a-zA-Z0-9.\\-_]"), "_")

    /** 去掉作者习惯性加上的包裹反引号（`` `1.2.3` `` → `1.2.3`）。 */
    fun stripTicks(s: String): String {
        val t = s.trim()
        return if (t.startsWith("`") && t.endsWith("`") && t.length >= 2) {
            t.substring(1, t.length - 1)
        } else {
            t
        }
    }
}

/** 兼容旧调用点的顶层函数名（保持 `sanitizeVersionString(...)` 调用形式不变）。 */
fun sanitizeVersionString(version: String): String = ModuleVersion.sanitize(version)
