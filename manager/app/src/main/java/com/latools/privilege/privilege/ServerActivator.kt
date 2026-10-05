package com.latools.privilege.privilege

import com.latools.privilege.privilegeApp

/**
 * Builds the one-shot ADB command that starts our vendored shell server.
 *
 * The server runs as the ADB shell user (uid 2000) and is what gives this app
 * its own privilege — no Shizuku app has to be installed. It mirrors what
 * Shizuku's own starter does: run `app_process` against our APK and load the
 * server main class.
 *
 * One caveat drives the shape of the command: `app_process` only reads the dex
 * files listed in CLASSPATH, and a modern APK is split across ~20 of them.
 * Pointing CLASSPATH at the APK therefore only exposes the primary dex, so the
 * command first unpacks every `classes*.dex` into a directory and puts all of
 * them on CLASSPATH.
 */
object ServerActivator {

    /** Main class of the vendored Shizuku server, living inside our APK. */
    const val SERVER_MAIN_CLASS = "rikka.shizuku.server.ShizukuService"

    /** Process name shown in `ps`, namespaced to us. */
    const val SERVER_PROCESS_NAME = "com.latools.privilege:server"

    /** Scratch directory the dex files are unpacked into. */
    const val DEX_DIR = "/data/local/tmp/latools-privilege"

    /** Path of the installed APK, used as the source of the dex files. */
    val apkPath: String
        get() = privilegeApp.applicationInfo.sourceDir

    /** Whether the shell server process is currently alive. */
    fun isServerRunning(): Boolean = runCatching {
        PrivilegeManager.exec("ps -A -o NAME | grep -F '$SERVER_PROCESS_NAME'").stdout
            .any { it.contains(SERVER_PROCESS_NAME) }
    }.getOrDefault(false)

    /**
     * Stop the shell server — this is what "取消激活" does for the Shizuku
     * layer. Killing the process drops the binder, so the app loses its own
     * privilege until it is started again.
     */
    fun stopServer(): Boolean = runCatching {
        PrivilegeManager.exec("pkill -f '$SERVER_PROCESS_NAME'").isSuccess
    }.getOrDefault(false)

    /**
     * On-device command (no `adb` prefix). Unpacks the dex files, then starts
     * the server with all of them on CLASSPATH.
     */
    fun buildOnDeviceCommand(): String = buildString {
        append("rm -rf $DEX_DIR; mkdir -p $DEX_DIR; ")
        append("cd $DEX_DIR && unzip -o -q '$apkPath' 'classes*.dex'; ")
        append("CLASSPATH=\$(ls $DEX_DIR/*.dex | tr '\\n' ':') ")
        append("app_process /system/bin --nice-name=$SERVER_PROCESS_NAME $SERVER_MAIN_CLASS")
    }

    /**
     * The exact command the user runs once from a computer with adb, or from a
     * terminal on the device where root is available.
     */
    fun buildStartCommand(): String = "adb shell \"${buildOnDeviceCommand()}\""

    /** Same thing, but kept running in the background so adb can disconnect. */
    fun buildBackgroundStartCommand(): String =
        "adb shell \"nohup sh -c '${buildOnDeviceCommand()}' > /data/local/tmp/latools-privilege.log 2>&1 &\""
}
