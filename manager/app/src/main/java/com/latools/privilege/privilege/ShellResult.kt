package com.latools.privilege.privilege

/**
 * Result of running a shell command through a privilege backend.
 *
 * [code] is the process exit status, or -1 when the command never started
 * (backend missing, not granted, IO failure, ...).
 */
data class ShellResult(
    val code: Int,
    val stdout: List<String>,
    val stderr: List<String>,
) {
    val isSuccess: Boolean get() = code == 0

    val stdoutText: String get() = stdout.joinToString("\n")

    val stderrText: String get() = stderr.joinToString("\n")

    /** Everything the command printed, stdout first. Handy for diagnostics. */
    val mergedText: String get() = (stdout + stderr).joinToString("\n").trim()

    companion object {
        fun failure(message: String, code: Int = -1) = ShellResult(code, emptyList(), listOf(message))

        /** Build from the raw `[code, stdout, stderr]` contract used by the AIDL layer. */
        fun fromTriple(raw: Array<String>?): ShellResult {
            if (raw == null || raw.size < 3) {
                return failure("malformed result from privilege backend")
            }
            val code = raw[0].trim().toIntOrNull() ?: -1
            return ShellResult(code, raw[1].toOutputLines(), raw[2].toOutputLines())
        }

        fun toTriple(result: ShellResult): Array<String> = arrayOf(
            result.code.toString(),
            result.stdoutText,
            result.stderrText,
        )

        private fun String.toOutputLines(): List<String> = if (isEmpty()) emptyList() else lines()
    }
}
