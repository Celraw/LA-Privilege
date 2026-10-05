package com.latools.privilege.privilege

import com.latools.privilege.privilegeApp
import rikka.shizuku.Shizuku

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

    /**
     * Process name the server actually runs under.
     *
     * The activation path goes through `libshizuku.so` (Shizuku's own starter),
     * which names the process `shizuku_server`; the manual `app_process`
     * command below uses [MANUAL_PROCESS_NAME] instead. Both have to be
     * recognized, because a server started by hand is still a server.
     */
    const val SERVER_PROCESS_NAME = "shizuku_server"

    /** Process name used by [buildOnDeviceCommand]. */
    const val MANUAL_PROCESS_NAME = "com.latools.privilege:server"

    /** Scratch directory the dex files are unpacked into. */
    const val DEX_DIR = "/data/local/tmp/latools-privilege"

    /** Path of the installed APK, used as the source of the dex files. */
    val apkPath: String
        get() = privilegeApp.applicationInfo.sourceDir

    /**
     * Stop the shell server — this is what "取消激活" does for the Shizuku
     * layer.
     *
     * The reliable way is to ask the server to exit: it knows it is ours, so
     * nothing depends on guessing a process name - which is exactly what broke
     * here before, because the name was taken from the manual command while the
     * running process is the one `libshizuku.so` starts. Killing by name stays
     * as the fallback for when the binder is already gone but the process is
     * not.
     */
    fun stopServer(): Boolean {
        val exited = runCatching {
            Shizuku.exit()
            true
        }.getOrDefault(false)
        if (exited) return true

        return runCatching {
            // pidof matches the process name, not the command line, so the
            // shell running this very command cannot match itself.
            PrivilegeManager.exec(
                "kill -9 \$(pidof $SERVER_PROCESS_NAME) 2>/dev/null; " +
                    "kill -9 \$(pidof $MANUAL_PROCESS_NAME) 2>/dev/null; true"
            ).isSuccess
        }.getOrDefault(false)
    }

    /**
     * On-device command (no `adb` prefix). Unpacks the dex files, then starts
     * the server with all of them on CLASSPATH.
     */
    fun buildOnDeviceCommand(): String = buildString {
        append("rm -rf $DEX_DIR; mkdir -p $DEX_DIR; ")
        append("cd $DEX_DIR && unzip -o -q '$apkPath' 'classes*.dex'; ")
        append("CLASSPATH=\$(ls $DEX_DIR/*.dex | tr '\\n' ':') ")
        append("app_process /system/bin --nice-name=$MANUAL_PROCESS_NAME $SERVER_MAIN_CLASS")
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
