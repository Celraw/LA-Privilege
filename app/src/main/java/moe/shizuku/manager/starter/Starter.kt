package moe.shizuku.manager.starter

import com.latools.privilege.privilegeApp
import java.io.File

/*
 * Shizuku's starter, moved verbatim. The only substitution is Shizuku's own
 * Application singleton (`moe.shizuku.manager.application`) for this app's
 * `privilegeApp`, which exposes the same ApplicationInfo.
 */
object Starter {

    private val starterFile = File(privilegeApp.applicationInfo.nativeLibraryDir, "libshizuku.so")

    val userCommand: String = starterFile.absolutePath

    val adbCommand = "adb shell $userCommand"

    val internalCommand = "$userCommand --apk=${privilegeApp.applicationInfo.sourceDir}"
}