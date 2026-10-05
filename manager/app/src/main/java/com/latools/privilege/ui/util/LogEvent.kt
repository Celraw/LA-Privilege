package com.latools.privilege.ui.util

import android.content.Context
import android.os.Build
import android.system.Os
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.ui.screen.home.getManagerVersion
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

fun getBugreportFile(context: Context): File {

    val bugreportDir = File(context.cacheDir, "bugreport")
    bugreportDir.mkdirs()

    val processFile = File(bugreportDir, "process.txt")
    val dmesgFile = File(bugreportDir, "dmesg.txt")
    val logcatFile = File(bugreportDir, "logcat.txt")
    val tombstonesFile = File(bugreportDir, "tombstones.tar.gz")
    val dropboxFile = File(bugreportDir, "dropbox.tar.gz")
    val pstoreFile = File(bugreportDir, "pstore.tar.gz")
    // Xiaomi/Readmi devices have diag in /data/vendor/diag
    val diagFile = File(bugreportDir, "diag.tar.gz")
    val oplusFile = File(bugreportDir, "oplus.tar.gz")
    val bootlogFile = File(bugreportDir, "bootlog.tar.gz")
    val mountsFile = File(bugreportDir, "mounts.txt")
    val fileSystemsFile = File(bugreportDir, "filesystems.txt")
    val adbFileTree = File(bugreportDir, "adb_tree.txt")
    val adbFileDetails = File(bugreportDir, "adb_details.txt")
    val ksuFileSize = File(bugreportDir, "ksu_size.txt")
    val appListFile = File(bugreportDir, "packages.txt")
    val propFile = File(bugreportDir, "props.txt")
    val allowListFile = File(bugreportDir, "allowlist.bin")
    val procModules = File(bugreportDir, "proc_modules.txt")
    val bootConfig = File(bugreportDir, "boot_config.txt")
    val kernelConfig = File(bugreportDir, "defconfig.gz")
    val kallsyms = File(bugreportDir, "kallsyms.txt")

    // busybox ps has very few features for embed devices
    PrivilegeManager.exec("toybox ps -T -A -w -o PID,TID,UID,COMM,CMDLINE,CMD,LABEL,STAT,WCHAN > ${processFile.absolutePath}")
    PrivilegeManager.exec("dmesg -r > ${dmesgFile.absolutePath}")
    PrivilegeManager.exec("logcat -b all -v uid -d > ${logcatFile.absolutePath}")
    PrivilegeManager.exec("tar -czf ${tombstonesFile.absolutePath} -C /data/tombstones .")
    PrivilegeManager.exec("tar -czf ${dropboxFile.absolutePath} -C /data/system/dropbox .")
    PrivilegeManager.exec("tar -czf ${pstoreFile.absolutePath} -C /sys/fs/pstore .")
    PrivilegeManager.exec("tar -czf ${diagFile.absolutePath} -C /data/vendor/diag . --exclude=./minidump.gz")
    PrivilegeManager.exec("tar -czf ${oplusFile.absolutePath} -C /mnt/oplus/op2/media/log/boot_log/ .")
    PrivilegeManager.exec("tar -czf ${bootlogFile.absolutePath} -C /data/adb/ksu/log .")

    PrivilegeManager.exec("cat /proc/1/mountinfo > ${mountsFile.absolutePath}")
    PrivilegeManager.exec("cat /proc/filesystems > ${fileSystemsFile.absolutePath}")
    PrivilegeManager.exec("busybox tree /data/adb > ${adbFileTree.absolutePath}")
    PrivilegeManager.exec("ls -alRZ /data/adb > ${adbFileDetails.absolutePath}")
    PrivilegeManager.exec("du -sh /data/adb/ksu/* > ${ksuFileSize.absolutePath}")
    PrivilegeManager.exec("cp /data/system/packages.list ${appListFile.absolutePath}")
    PrivilegeManager.exec("getprop > ${propFile.absolutePath}")
    PrivilegeManager.exec("cp /data/adb/ksu/.allowlist ${allowListFile.absolutePath}")
    PrivilegeManager.exec("cp /proc/modules ${procModules.absolutePath}")
    PrivilegeManager.exec("cp /proc/bootconfig ${bootConfig.absolutePath}")
    PrivilegeManager.exec("cp /proc/config.gz ${kernelConfig.absolutePath}")
    PrivilegeManager.exec($$"ORIG=$(cat /proc/sys/kernel/kptr_restrict); echo 1 > /proc/sys/kernel/kptr_restrict; cat /proc/kallsyms > $${kallsyms.absolutePath}; echo $ORIG > /proc/sys/kernel/kptr_restrict")

    val selinux = PrivilegeManager.exec("getenforce").stdoutText

    // basic information
    val buildInfo = File(bugreportDir, "basic.txt")
    PrintWriter(FileWriter(buildInfo)).use { pw ->
        pw.println("Kernel: ${System.getProperty("os.version")}")
        pw.println("BRAND: " + Build.BRAND)
        pw.println("MODEL: " + Build.MODEL)
        pw.println("PRODUCT: " + Build.PRODUCT)
        pw.println("MANUFACTURER: " + Build.MANUFACTURER)
        pw.println("SDK: " + Build.VERSION.SDK_INT)
        pw.println("PREVIEW_SDK: " + Build.VERSION.PREVIEW_SDK_INT)
        pw.println("FINGERPRINT: " + Build.FINGERPRINT)
        pw.println("DEVICE: " + Build.DEVICE)
        pw.println("Manager: " + getManagerVersion(context))
        pw.println("SELinux: $selinux")

        val uname = Os.uname()
        pw.println("KernelRelease: ${uname.release}")
        pw.println("KernelVersion: ${uname.version}")
        pw.println("Machine: ${uname.machine}")
        pw.println("Nodename: ${uname.nodename}")
        pw.println("Sysname: ${uname.sysname}")

        val ksuKernel = PrivilegeApi.version
        pw.println("KernelSU: $ksuKernel")
        val safeMode = PrivilegeApi.isSafeMode
        pw.println("SafeMode: $safeMode")
        val lkmMode = PrivilegeApi.isLkmMode
        pw.println("LKM: $lkmMode")
    }

    // modules
    val modulesFile = File(bugreportDir, "modules.json")
    modulesFile.writeText(listModules())

    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH_mm")
    val current = LocalDateTime.now().format(formatter)

    val targetFile = File(context.cacheDir, "LAToolsPrivilege_bugreport_${current}.tar.gz")

    PrivilegeManager.exec("tar czf ${targetFile.absolutePath} -C ${bugreportDir.absolutePath} .")
    PrivilegeManager.exec("rm -rf ${bugreportDir.absolutePath}")
    PrivilegeManager.exec("chmod 0644 ${targetFile.absolutePath}")

    return targetFile
}

