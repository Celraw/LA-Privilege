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
    val mountsFile = File(bugreportDir, "mounts.txt")
    val fileSystemsFile = File(bugreportDir, "filesystems.txt")
    val adbFileTree = File(bugreportDir, "adb_tree.txt")
    val adbFileDetails = File(bugreportDir, "adb_details.txt")
    val appListFile = File(bugreportDir, "packages.txt")
    val propFile = File(bugreportDir, "props.txt")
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
    /*
     * 这里原先是 `tar -czf bootlog.tar.gz -C /data/adb/ksu/log .` —— 收集 KernelSU 内核模块的日志。
     *
     * 本模块只走 Shizuku/Dhizuku，**不存在 /data/adb/ksu 这个目录**，
     * 那条命令每次都失败并留下一个空的 bootlog.tar.gz：排查时看到"有文件但是空的"，
     * 比直接没有更浪费时间。所以整条删掉，不再产出这个误导性的空文件。
     */

    PrivilegeManager.exec("cat /proc/1/mountinfo > ${mountsFile.absolutePath}")
    PrivilegeManager.exec("cat /proc/filesystems > ${fileSystemsFile.absolutePath}")
    PrivilegeManager.exec("busybox tree /data/adb > ${adbFileTree.absolutePath}")
    PrivilegeManager.exec("ls -alRZ /data/adb > ${adbFileDetails.absolutePath}")
    /*
     * 这里原先还有两条收集 KernelSU 状态的命令（统计插件目录体积、导出授权名单）。
     * 同样因为本模块没有内核模块而必然失败，只留下空文件 —— 一并删除。
     * 授权名单现在的来源是模块自己的 GrantStore，不在 /data/adb 下，
     * 需要时应在别处单独导出。
     *
     * ⚠️ 写这条注释时踩过一个坑：原路径里的通配写法含 `*` 和斜杠，
     *    在块注释里会被当成注释结束符，导致后续代码整段被吞、编译报 Unclosed comment。
     *    在块注释里提到路径时，别把通配符和斜杠直接连写。
     */
    PrivilegeManager.exec("cp /data/system/packages.list ${appListFile.absolutePath}")
    PrivilegeManager.exec("getprop > ${propFile.absolutePath}")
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

        /*
         * 原先这里打印 "KernelSU: <version>"。
         *
         * 本模块只走 Shizuku / Dhizuku，`PrivilegeApi.version` 返回的是**提权门面自己的
         * 契约版本**，跟 KernelSU 内核无关。打在 bugreport 里叫 KernelSU 会误导排查
         * （有人会去查内核模块版本，而这里根本没有内核模块）。
         */
        pw.println("PrivilegeApiVersion: ${PrivilegeApi.version}")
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

