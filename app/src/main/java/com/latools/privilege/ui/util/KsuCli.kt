package com.latools.privilege.ui.util

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.runBlocking
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.module.AxModuleManager
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.ShellResult
import com.latools.privilege.privilegeApp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Privileged command helpers.
 *
 * This used to be a libsu based `su` wrapper (plus the ksud daemon). It now
 * funnels everything through [PrivilegeManager], so commands run as the ADB
 * shell (via Shizuku) or as the device owner (via Dhizuku) — never as root.
 *
 * Function signatures are kept as close to the original as possible so the
 * Manager UI keeps compiling unchanged.
 */
private const val TAG = "KsuCli"

data class FlashResult(val code: Int, val err: String, val showReboot: Boolean)

object KsuCli {
    /** True when a privilege backend is connected and usable. */
    val isReady: Boolean get() = PrivilegeManager.status.value.connected
}

/** A privileged backend is available. */
fun rootAvailable(): Boolean = PrivilegeManager.status.value.connected

/** Run a raw shell command through the active backend. */
fun execCommand(command: String): ShellResult = PrivilegeManager.exec(command)

/*
 * 这里原先还有 `execKsud(args, newShell, globalMnt)` —— 转发 ksud 子命令的遗留入口。
 *
 * 它的实现只是 `Log.i(...); return connected`（**什么都不做**，只回报后端是否连着），
 * 因为本模块没有 ksud 守护进程。逐个 grep 确认零调用方后删除。
 *
 * 保留一个"永远不做事的转发函数"比没有更危险：调用方会以为命令真的执行了 ——
 * 对提权模块来说，这正是最不该出现的一类误解。
 */

fun Uri.getFileName(context: Context): String? {
    var fileName: String? = null
    val contentResolver: ContentResolver = context.contentResolver
    val cursor: Cursor? = contentResolver.query(this, null, null, null, null)
    cursor?.use {
        if (it.moveToFirst()) {
            val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) fileName = it.getString(index)
        }
    }
    return fileName
}

/** Kept for callers that still flash a KernelSU image; unsupported now. */
fun install() {
    Log.i(TAG, "install(): kernel installation is not supported in this build")
}

// ---- modules ---------------------------------------------------------------

/**
 * Modules as a JSON array, in the exact shape ksud used to print it, so
 * [com.latools.privilege.data.repository.ModuleRepositoryImpl] keeps working.
 */
fun listModules(): String {
    val modules = runCatching { runBlocking { AxModuleManager.list() } }.getOrDefault(emptyList())
    val array = JSONArray()
    modules.forEach { module ->
        array.put(
            JSONObject().apply {
                put("id", module.id)
                put("name", module.name)
                put("author", module.author.ifBlank { "Unknown" })
                put("version", module.version.ifBlank { "Unknown" })
                put("versionCode", module.versionCode)
                put("description", module.description)
                put("enabled", module.enabled)
                put("update", false)
                put("remove", module.markedForRemoval)
                put("updateJson", "")
                put("web", module.hasWebUi)
                put("action", module.hasActionScript)
                put("metamodule", false)
                put("actionIcon", "")
                put("webuiIcon", "")
            }
        )
    }
    return array.toString()
}

fun getModuleCount(): Int = runCatching { JSONArray(listModules()).length() }.getOrDefault(0)

fun getSuperuserCount(): Int = PrivilegeApi.getSuperuserCount()

fun toggleModule(id: String, enable: Boolean): Boolean = runBlocking {
    val module = AxModuleManager.list().firstOrNull { it.id == id } ?: return@runBlocking false
    AxModuleManager.setEnabled(module, enable)
}

fun undoUninstallModule(id: String): Boolean {
    // AxManager removes a module in one step; there is nothing to undo.
    Log.i(TAG, "undoUninstallModule($id): unsupported")
    return false
}

fun uninstallModule(id: String): Boolean = runBlocking {
    val module = AxModuleManager.list().firstOrNull { it.id == id } ?: return@runBlocking false
    AxModuleManager.uninstall(module)
}

fun flashModule(
    uri: Uri,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
): FlashResult {
    val result = runCatching {
        runBlocking { AxModuleManager.install(privilegeApp, uri, onStdout) }
    }.getOrElse { return FlashResult(-1, it.message ?: "install failed", false) }

    return result.fold(
        onSuccess = {
            onStdout("installed ${it.name}")
            FlashResult(0, "", false)
        },
        onFailure = {
            onStderr(it.message ?: "install failed")
            FlashResult(-1, it.message ?: "", false)
        },
    )
}

fun runModuleAction(
    moduleId: String,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
): Boolean = runBlocking {
    val module = AxModuleManager.list().firstOrNull { it.id == moduleId } ?: return@runBlocking false
    val result = AxModuleManager.runAction(module)
    if (result.stdoutText.isNotBlank()) onStdout(result.stdoutText)
    if (result.stderrText.isNotBlank()) onStderr(result.stderrText)
    result.isSuccess
}

// ---- boot image operations: 已全部移除 -------------------------------------
/*
 * 这里原先有一整套「刷写内核 / 引导镜像」的 API：
 *
 *     LkmSelection（LkmUri / KmiString / KmiNone）、restoreBoot、uninstallPermanently、
 *     installBoot、downloadBoot —— 以及私有的 unsupported() 占位实现
 *
 * 它们在本版本里**全部是空壳**（每个都是 `onStderr(unsupported().err); return unsupported()`），
 * 因为内核算法的前提是往 boot 分区写东西，而本模块只走 Shizuku / Dhizuku：
 * shell(uid 2000) **没有权限写 boot 分区**，这条路径从原理上就不可能成立。
 *
 * 逐个核对后确认**零调用方**（全仓 grep：installBoot / downloadBoot / restoreBoot /
 * uninstallPermanently 只出现在各自的定义处），所以整块删除，而不是留一堆
 * "声明了但永远返回失败"的函数 —— 那种代码最容易被后来人当成可用功能去调用，
 * 然后在真机上得到一个没有任何解释的失败。
 *
 * ⚠️ 注意 `flashModule` **没有**一起删：它虽然也在本文件里，但已经被改造成
 * 走 `AxModuleManager.install()` 装 **AxManager 插件**（不是内核模块），
 * 是插件安装的正经入口，仍在使用（见 FlashUtils.kt）。
 */

// ---- device control --------------------------------------------------------

fun reboot(reason: String = "") {
    val command = if (reason.isEmpty()) {
        "/system/bin/svc power reboot || /system/bin/reboot"
    } else {
        "/system/bin/svc power reboot $reason || /system/bin/reboot $reason"
    }
    PrivilegeManager.exec(command)
}

fun forceStopApp(packageName: String, userId: Int? = null) {
    val userArg = userId?.let { " --user $it" } ?: ""
    val result = PrivilegeManager.exec("am force-stop$userArg $packageName")
    Log.i(TAG, "force stop $packageName result: ${result.code}")
}

fun launchApp(packageName: String, userId: Int? = null) {
    val userArg = userId?.let { " --user $it" } ?: ""
    val result = PrivilegeManager.exec(
        "cmd package resolve-activity --brief$userArg $packageName | tail -n 1 | xargs cmd activity start-activity$userArg -n"
    )
    Log.i(TAG, "launch $packageName result: ${result.code}")
}

fun restartApp(packageName: String, userId: Int? = null) {
    forceStopApp(packageName, userId)
    launchApp(packageName, userId)
}

// ---- legacy feature probes: 已删除 -----------------------------------------
/*
 * 这一整块是 KernelSU 内核特性的"探针"与"SELinux 策略读写 / 分区查询"，现在全部删除：
 *
 *     getFeatureStatus / getFeaturePersistValue   读内核 feature 开关
 *     isSepolicyValid / getSepolicy / setSepolicy 读写每个应用的 SELinux 策略
 *     hasMagisk                                   探测 Magisk
 *     getCurrentKmi / getSupportedKmis            读内核模块接口版本
 *     isAbDevice / getDefaultPartition / getSlotSuffix / getAvailablePartitions
 *                                                 引导分区 / A-B 分区查询
 *
 * 它们在本模块里**全部是常量返回**（""、null、true、false、空列表），因为对应的内核
 * 机制根本不存在：本模块只走 Shizuku / Dhizuku，两个后端都在用户态 —— 既没有内核
 * feature 开关，也没有权限改 SELinux 策略（`u:r:shell:s0` 域做不到），更不刷任何分区。
 *
 * 逐个 grep 确认零真实调用方后整批删除（`setSepolicy` 仅剩一个未使用的 import，
 * 已一并清掉）。留着的风险不是"多几个没用的函数"，而是**它们看起来像能力**：
 * 谁照着它们写功能，就会得到一个静默失败的结果 ——
 * 对提权模块来说，"以为命令执行了但其实没有"是最危险的一类误解。
 *
 * ⚠️ 注意 `downloadsDir()` **保留**：它不是内核相关的探针，而是真的在用
 *    （导出日志时定位下载目录）。
 */

internal fun downloadsDir(): File =
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
