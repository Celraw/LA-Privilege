package com.latools.privilege.module

/**
 * AxManager plugin root. AxManager keeps its unrooted modules inside the shell
 * app's device-protected data directory, which we reach through Shizuku or
 * Dhizuku instead of root.
 *
 * Reference: https://fahrez182.github.io/AxManager/plugin/what-is-plugin.html
 */
const val AXERON_PLUGIN_ROOT = "/data/user_de/0/com.android.shell/axeron/plugins"

/** Well known file names inside a plugin directory. */
object AxModuleFiles {
    // 沿用 AxManager 的 module.prop 约定（不是 KernelSU 的格式）：这里只认
    // axeronPlugin 字段，kernelsu/ksud 那套元数据在本模块里没有任何意义。
    const val PROPS = "module.prop"
    const val DISABLE = "disable"
    const val REMOVE = "remove"
    const val ACTION = "action.sh"
    const val UNINSTALL = "uninstall.sh"
    const val CUSTOMIZE = "customize.sh"
    const val WEBROOT = "webroot"
    const val WEBROOT_INDEX = "webroot/index.html"
}

/** Parsed `module.prop` of an AxManager plugin. */
data class AxModuleProps(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String,
    val axeronPlugin: Int,
) {
    companion object {
        fun parse(text: String): AxModuleProps {
            val map = text.lineSequence()
                .mapNotNull { line ->
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
                    val idx = trimmed.indexOf('=')
                    if (idx <= 0) return@mapNotNull null
                    trimmed.substring(0, idx).trim() to trimmed.substring(idx + 1).trim()
                }
                .toMap()
            return AxModuleProps(
                id = map["id"].orEmpty(),
                name = map["name"].orEmpty(),
                version = map["version"].orEmpty(),
                versionCode = map["versionCode"]?.toIntOrNull() ?: 0,
                author = map["author"].orEmpty(),
                description = map["description"].orEmpty(),
                axeronPlugin = map["axeronPlugin"]?.toIntOrNull() ?: 0,
            )
        }
    }
}

/** A plugin installed in the AxManager environment. */
data class AxModule(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String,
    val enabled: Boolean,
    val markedForRemoval: Boolean,
    val hasWebUi: Boolean,
    val hasActionScript: Boolean,
) {
    /** Absolute directory of this plugin inside the privileged environment. */
    val path: String get() = "$AXERON_PLUGIN_ROOT/$id"
}

/**
 * One entry of a plugin zip, kept in memory while the archive is being
 * inspected. Plugin zips are small (a few hundred KB up to a few MB), so
 * buffering avoids the App/privileged-process file permission dance.
 */
data class ZipEntryPayload(val name: String, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ZipEntryPayload) return false
        return name == other.name && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * name.hashCode() + bytes.contentHashCode()
}
