package com.latools.privilege.adb

import com.latools.privilege.privilegeApp
import java.io.File

/**
 * Locates the native starter inside the installed APK's native library dir.
 *
 * Shizuku ships its privileged bootstrap as an executable named `libshizuku.so`
 * (the `.so` suffix is only there so the packaging step keeps it). Running it
 * with `--apk` lets it map our APK and bring the server process up as the ADB
 * user - this is the exact command Shizuku sends over adb, kept unmodified.
 */
object Starter {

    private val starterFile = File(privilegeApp.applicationInfo.nativeLibraryDir, "libshizuku.so")

    val userCommand: String = starterFile.absolutePath

    val adbCommand = "adb shell $userCommand"

    val internalCommand = "$userCommand --apk=${privilegeApp.applicationInfo.sourceDir}"
}
