plugins {
    alias(libs.plugins.agp.app) apply false
    alias(libs.plugins.kotlin) apply false
    alias(libs.plugins.compose.compiler) apply false
}

extra["androidMinSdkVersion"] = 31
extra["androidTargetSdkVersion"] = 37
extra["androidCompileSdkVersion"] = 37
extra["androidCompileSdkVersionMinor"] = 0
extra["androidBuildToolsVersion"] = "37.0.0"
extra["androidSourceCompatibility"] = JavaVersion.VERSION_21
extra["androidTargetCompatibility"] = JavaVersion.VERSION_21
/*
 * 允许 CI/本地显式覆盖版本号。
 *
 * 版本号默认由 git commit count 推导，未提交的改动不会自动 +1；而模块更新
 * （工具箱内置 APK）必须靠 versionCode 变大才会提示更新。发版时可显式传入：
 *   -PLATOOLS_VERSION_CODE=12709 -PLATOOLS_VERSION_NAME=1.0.0-adbopt
 */
extra["managerVersionCode"] = (findProperty("LATOOLS_VERSION_CODE") as String?)?.toIntOrNull()
    ?: getVersionCode()
extra["managerVersionName"] = (findProperty("LATOOLS_VERSION_NAME") as String?)?.takeIf { it.isNotBlank() }
    ?: getVersionName()

fun getGitCommitCount(): Int {
    return runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("git", "rev-list", "--count", "HEAD"))
        process.inputStream.bufferedReader().use { it.readText().trim().toInt() }
    }.getOrDefault(0)
}

fun getGitDescribe(): String {
    // Deliberately not `git describe`: the repository history still carries
    // upstream tags, and a build should identify itself, not its ancestry.
    return runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("git", "rev-parse", "--short", "HEAD"))
        process.inputStream.bufferedReader().use { it.readText().trim() }
    }.getOrDefault("dev")
}

fun getVersionCode(): Int {
    return 10000 + getGitCommitCount()
}

fun getVersionName(): String {
    return "1.0.0-${getGitDescribe()}"
}
