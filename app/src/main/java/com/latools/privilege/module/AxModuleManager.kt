package com.latools.privilege.module

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.ShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.util.zip.ZipInputStream

/**
 * Reads, installs, uninstalls and drives **AxManager plugins** — the unrooted
 * module format that lives in the shell app's device-protected data directory.
 *
 * Everything here goes through [PrivilegeManager], so a working Shizuku or
 * Dhizuku connection is the only prerequisite; root is never involved.
 */
object AxModuleManager {

    private const val TAG = "AxModuleManager"

    /** AxManager plugin server API level we implement. */
    const val AXERON_API = 10400

    private val ID_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9._-]+$")

    /**
     * Shell snippet that dumps every installed plugin together with its status
     * flags, in a format that is trivial to parse on the Kotlin side.
     */
    private val LIST_SCRIPT = """
        ROOT=$AXERON_PLUGIN_ROOT
        for d in "${'$'}ROOT"/*/; do
          [ -f "${'$'}d/module.prop" ] || continue
          echo "@@MODULE $(basename "${'$'}d")"
          cat "${'$'}d/module.prop"
          [ -f "${'$'}d/disable" ] && echo "@@DISABLE"
          [ -f "${'$'}d/remove" ] && echo "@@REMOVE"
          [ -f "${'$'}d/webroot/index.html" ] && echo "@@WEBUI"
          [ -f "${'$'}d/action.sh" ] && echo "@@ACTION"
          echo "@@END"
        done
        echo "@@DONE"
    """.trimIndent()

    /** List every plugin AxManager currently has installed. */
    suspend fun list(): List<AxModule> = withContext(Dispatchers.IO) {
        val result = PrivilegeManager.exec(LIST_SCRIPT)
        if (!result.isSuccess && result.stdout.isEmpty()) {
            Log.w(TAG, "list failed: ${result.mergedText}")
            return@withContext emptyList()
        }
        parseListing(result.stdout)
    }

    /** Install a plugin from a module zip chosen by the user. */
    suspend fun install(
        context: Context,
        uri: Uri,
        onLog: (String) -> Unit,
    ): Result<AxModule> = withContext(Dispatchers.IO) {
        runCatching {
            if (!PrivilegeManager.initialized) error("权限管理器尚未初始化")

            val entries = readZip(context, uri)
            val propsBytes = entries.firstOrNull { it.name == AxModuleFiles.PROPS }?.bytes
                ?: error("压缩包中缺少 ${AxModuleFiles.PROPS}，不是有效的 AxManager 模块")
            val props = AxModuleProps.parse(String(propsBytes, Charsets.UTF_8))
            if (!ID_REGEX.matches(props.id)) {
                error("模块 id 不合法：\"${props.id}\"（需匹配 ^[a-zA-Z][a-zA-Z0-9._-]+）")
            }

            val directory = "$AXERON_PLUGIN_ROOT/${props.id}"
            onLog("安装目标：$directory")
            onLog("共 ${entries.size} 个文件")

            if (!writeEntries(directory, entries, onLog)) error("写入模块文件失败")

            runCustomize(directory, onLog)

            onLog("安装完成：${props.name.ifBlank { props.id }}")
            AxModule(
                id = props.id,
                name = props.name.ifBlank { props.id },
                version = props.version,
                versionCode = props.versionCode,
                author = props.author,
                description = props.description,
                enabled = true,
                markedForRemoval = false,
                hasWebUi = entries.any { it.name == AxModuleFiles.WEBROOT_INDEX },
                hasActionScript = entries.any { it.name == AxModuleFiles.ACTION },
            )
        }.onFailure { Log.w(TAG, "install failed", it) }
    }

    /** Run the module's uninstall script (when present) and delete its folder. */
    suspend fun uninstall(module: AxModule, onLog: (String) -> Unit = {}): Boolean =
        withContext(Dispatchers.IO) {
            val script = "${module.path}/${AxModuleFiles.UNINSTALL}"
            if (PrivilegeManager.fileExists(script)) {
                onLog("执行卸载脚本")
                val result = PrivilegeManager.exec("cd '${module.path}' && sh ${AxModuleFiles.UNINSTALL} 2>&1")
                onLog(result.mergedText)
            }
            val removed = PrivilegeManager.removePath(module.path)
            if (!removed) onLog("删除目录失败：${module.path}")
            removed
        }

    /** Enable/disable by creating or deleting AxManager's `disable` flag file. */
    suspend fun setEnabled(module: AxModule, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val command = if (enabled) {
            "rm -f '${module.path}/${AxModuleFiles.DISABLE}'"
        } else {
            "touch '${module.path}/${AxModuleFiles.DISABLE}'"
        }
        PrivilegeManager.exec(command).isSuccess
    }

    /** Run `action.sh`, which AxManager exposes as the module's Action button. */
    suspend fun runAction(module: AxModule): ShellResult = withContext(Dispatchers.IO) {
        PrivilegeManager.exec(
            "cd '${module.path}' && MODDIR='${module.path}' AXERON=true sh ${AxModuleFiles.ACTION} 2>&1"
        )
    }

    /** Read the module's single-page WebUI. */
    suspend fun readWebUi(module: AxModule): String? = withContext(Dispatchers.IO) {
        PrivilegeManager.readFile("${module.path}/${AxModuleFiles.WEBROOT_INDEX}")?.takeIf { it.isNotBlank() }
    }

    // ---- internals ---------------------------------------------------------

    private fun writeEntries(
        directory: String,
        entries: List<ZipEntryPayload>,
        onLog: (String) -> Unit,
    ): Boolean {
        // Start from a clean directory so a reinstall cannot leave stale files.
        PrivilegeManager.removePath(directory)
        if (!PrivilegeManager.makeDirectory(directory)) {
            onLog("无法创建目录 $directory")
            return false
        }
        for (entry in entries) {
            val target = "$directory/${entry.name}"
            if (!PrivilegeManager.writeFile(target, entry.bytes)) {
                onLog("写入失败：${entry.name}")
                return false
            }
        }
        // AxManager modules expect their scripts to be executable.
        PrivilegeManager.exec("chmod -R 755 '$directory'")
        return true
    }

    /**
     * AxManager sources `customize.sh` after extraction. We call it as a plain
     * script with the documented environment so well behaved installers still
     * work; failures are reported but never abort the install.
     */
    private fun runCustomize(directory: String, onLog: (String) -> Unit) {
        val script = "$directory/${AxModuleFiles.CUSTOMIZE}"
        if (!PrivilegeManager.fileExists(script)) return
        onLog("执行 customize.sh")
        val command = buildString {
            append("cd '$directory' && ")
            append("AXERON=true AXERONVER=$AXERON_API BOOTMODE=true ")
            append("MODPATH='$directory' TMPDIR='/data/local/tmp' ")
            append("ARCH=$arch IS64BIT=$is64Bit API=${Build.VERSION.SDK_INT} ")
            append("sh ${AxModuleFiles.CUSTOMIZE} 2>&1")
        }
        onLog(PrivilegeManager.exec(command).mergedText)
    }

    private fun readZip(context: Context, uri: Uri): List<ZipEntryPayload> {
        val payloads = mutableListOf<ZipEntryPayload>()
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    // Never let a hostile archive escape the module directory.
                    if (name.contains("..")) continue
                    if (name.startsWith("META-INF/")) continue
                    payloads += ZipEntryPayload(name, zip.readBytes())
                }
            }
        } ?: error("无法读取所选文件")

        if (payloads.isEmpty()) error("压缩包为空")
        return payloads
    }

    private fun parseListing(lines: List<String>): List<AxModule> {
        val modules = mutableListOf<AxModule>()
        var id: String? = null
        val props = StringBuilder()
        var disabled = false
        var markedForRemoval = false
        var hasWebUi = false
        var hasAction = false

        fun flush() {
            val currentId = id ?: return
            val parsed = AxModuleProps.parse(props.toString())
            modules += AxModule(
                id = currentId,
                name = parsed.name.ifBlank { currentId },
                version = parsed.version,
                versionCode = parsed.versionCode,
                author = parsed.author,
                description = parsed.description,
                enabled = !disabled,
                markedForRemoval = markedForRemoval,
                hasWebUi = hasWebUi,
                hasActionScript = hasAction,
            )
        }

        for (line in lines) {
            when {
                line.startsWith("@@MODULE ") -> {
                    flush()
                    id = line.removePrefix("@@MODULE ").trim()
                    props.clear()
                    disabled = false
                    markedForRemoval = false
                    hasWebUi = false
                    hasAction = false
                }

                line.startsWith("@@END") -> {
                    flush()
                    id = null
                }

                line.startsWith("@@DONE") -> Unit
                line == "@@DISABLE" -> disabled = true
                line == "@@REMOVE" -> markedForRemoval = true
                line == "@@WEBUI" -> hasWebUi = true
                line == "@@ACTION" -> hasAction = true
                id != null -> props.appendLine(line)
            }
        }
        // Defensive: a truncated listing still yields the modules seen so far.
        flush()
        return modules
    }

    private val arch: String
        get() = when (Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a", "armeabi" -> "arm"
            "x86_64" -> "x64"
            "x86" -> "x86"
            else -> "arm64"
        }

    private val is64Bit: String
        get() = if (arch == "arm64" || arch == "x64") "true" else "false"
}
