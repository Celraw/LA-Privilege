package com.latools.privilege.shell

import android.os.Parcel
import android.os.Process
import com.latools.privilege.IPrivilegeShell
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Runs inside the Shizuku **user service** process, which means this code
 * executes with the identity Shizuku was started with: uid 2000 (ADB) or uid 0
 * when the user started Shizuku with root. Nothing in here needs root.
 *
 * Shizuku loads this class by name from our own APK, so it must keep a public
 * no-argument constructor and must not depend on application state.
 */
class PrivilegeShellService : IPrivilegeShell.Stub() {

    override fun exec(command: String): Array<String> {
        return try {
            val process = ProcessBuilder(SHELL, "-c", command)
                .directory(workingDirectory)
                .start()

            val stdout = process.inputStream.bufferedReader().use { it.readText() }
            val stderr = process.errorStream.bufferedReader().use { it.readText() }

            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return arrayOf("-1", stdout, stderr.ifBlank { "command timed out after ${TIMEOUT_SECONDS}s" })
            }
            arrayOf(process.exitValue().toString(), stdout, stderr)
        } catch (t: Throwable) {
            arrayOf("-1", "", t.message ?: t.javaClass.simpleName)
        }
    }

    override fun getUid(): Int = Process.myUid()

    override fun writeFile(path: String, data: ByteArray?, append: Boolean) {
        val target = File(path)
        target.parentFile?.mkdirs()
        FileOutputStream(target, append).use { it.write(data ?: ByteArray(0)) }
    }

    override fun makeDirectory(path: String) {
        File(path).mkdirs()
    }

    override fun removePath(path: String) {
        File(path).deleteRecursively()
    }

    override fun readFile(path: String): String {
        return runCatching {
            val file = File(path)
            if (!file.isFile) "" else file.readText()
        }.getOrDefault("")
    }

    override fun destroy() {
        shutdown()
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // Shizuku stops a user service by sending a transaction that is not part
        // of the AIDL contract (16777115 == its private "destroy" code). If we
        // ignore it the process would linger forever, because Shizuku never
        // kills user service processes itself.
        if (code == TRANSACTION_DESTROY) {
            shutdown()
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun shutdown() {
        Process.killProcess(Process.myPid())
    }

    private companion object {
        const val SHELL = "sh"
        const val TIMEOUT_SECONDS = 60L
        const val TRANSACTION_DESTROY = 16777115

        /** Shell keeps `/` as cwd; every real path used by callers is absolute. */
        val workingDirectory: File = File("/")
    }
}
