package com.latools.privilege.ui.util

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.Parcelable
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.runBlocking
import kotlinx.parcelize.Parcelize
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.core.tasks.ProbeResult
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

/**
 * Legacy entry point: callers pass a ksud sub-command such as
 * `feature set sulog 1`. There is no ksud anymore, so this just reports
 * whether the backend accepted a command.
 */
fun execKsud(args: String, newShell: Boolean = false, globalMnt: Boolean = false): Boolean {
    Log.i(TAG, "execKsud($args) is a no-op in the Shizuku/Dhizuku backend")
    return PrivilegeManager.status.value.connected
}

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

// ---- boot image operations (no longer supported) ---------------------------

@Parcelize
sealed class LkmSelection : Parcelable {
    @Parcelize
    data class LkmUri(val uri: Uri) : LkmSelection()

    @Parcelize
    data class KmiString(val value: String) : LkmSelection()

    @Parcelize
    data object KmiNone : LkmSelection()
}

private fun unsupported(): FlashResult {
    val message = "本版本不再支持内核/引导镜像刷写（已移除 Root 能力）"
    Log.i(TAG, message)
    return FlashResult(-1, message, false)
}

fun restoreBoot(onStdout: (String) -> Unit, onStderr: (String) -> Unit): FlashResult {
    onStderr(unsupported().err)
    return unsupported()
}

fun uninstallPermanently(onStdout: (String) -> Unit, onStderr: (String) -> Unit): FlashResult {
    onStderr(unsupported().err)
    return unsupported()
}

fun installBoot(
    bootUri: Uri?,
    lkm: LkmSelection,
    ota: Boolean,
    partition: String?,
    allowShell: Boolean,
    enableAdb: Boolean,
    forceBackup: Boolean,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
): FlashResult {
    onStderr(unsupported().err)
    return unsupported()
}

fun downloadBoot(
    url: String,
    partition: String,
    lkm: LkmSelection,
    allowShell: Boolean,
    enableAdb: Boolean,
    forceBackup: Boolean,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
): FlashResult {
    onStderr(unsupported().err)
    return unsupported()
}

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

// ---- legacy feature probes -------------------------------------------------

suspend fun getFeatureStatus(feature: String): String = ""

suspend fun getFeaturePersistValue(feature: String): Long? = null

fun isSepolicyValid(rules: String?): Boolean = true

fun getSepolicy(pkg: String): String = ""

fun setSepolicy(pkg: String, rules: String): Boolean = false

fun listAppProfileTemplates(): List<String> = emptyList()

fun getAppProfileTemplate(id: String): String = ""

fun setAppProfileTemplate(id: String, template: String): Boolean = false

fun deleteAppProfileTemplate(id: String): Boolean = false

// ---- misc ------------------------------------------------------------------

fun hasMagisk(): Boolean = false

suspend fun getCurrentKmi(): String = ""

suspend fun getSupportedKmis(): List<String> = emptyList()

suspend fun isAbDevice(): Boolean = false

suspend fun getDefaultPartition(): String = if (!android.os.Build.VERSION.RELEASE.contains("android12-")) "init_boot" else "boot"

suspend fun getSlotSuffix(ota: Boolean): String = ""

suspend fun getAvailablePartitions(): List<String> = emptyList()

internal fun downloadsDir(): File =
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

/**
 * Kept for the install screen. Probing a remote boot image was part of the
 * kernel flashing flow, which no longer exists here.
 */
suspend fun probeRemoteBootPartitions(url: String): ProbeResult = ProbeResult(emptyList(), null)
