package com.latools.privilege.server

import android.content.Context
import android.util.Log

/**
 * 「运行时受保护名单」的持久化。
 *
 * ## 为什么单独一个 prefs 文件，而不是塞进通用设置
 *
 * 这是**安全策略**，不是用户偏好：它决定哪些包不允许被"通过本模块强停 / 停用 /
 * 卸载 / 清数据"。安全策略混在一堆主题、动画开关里，容易在重构设置页时被顺手
 * 挪走或清空 —— 那种回归不会有任何编译期提示。独立文件 + 独立键名，
 * 谁能改它一目了然。
 *
 * ## 只增不减的原则
 *
 * 见 [CommandGuard.dynamicProtected]：运行时名单**只能追加**。这里也遵守同一原则 ——
 * 存储里的名字只在被显式 `setProtected(false)` 时移除，初始化出来的家族名单
 * 完全不受本存储影响（它在 CommandGuard 里由签名推导，谁也改不了）。
 */
internal object ProtectionStore {

    private const val TAG = "ProtectionStore"
    private const val PREFS = "latools_privilege_protection"
    private const val KEY_PACKAGES = "protected_packages"

    fun load(context: Context): Set<String> = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PACKAGES, emptySet())
            .orEmpty()
            .filter { it.isNotBlank() }
            .toSet()
    }.getOrElse {
        Log.w(TAG, "cannot load runtime protected list", it)
        emptySet()
    }

    fun save(context: Context, packages: Set<String>) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putStringSet(KEY_PACKAGES, packages)
                .apply()
        }.onFailure { Log.w(TAG, "cannot save runtime protected list", it) }
    }

    /**
     * 追加 / 移除一项，并把结果写回存储 + 应用到守卫。
     *
     * @return 是否发生了变化
     */
    fun update(context: Context, packageName: String, protect: Boolean): Boolean {
        if (packageName.isBlank()) return false
        val current = load(context)
        val updated = if (protect) current + packageName else current - packageName
        if (updated == current) {
            // 存储没变也要让守卫同步一次：进程内可能与存储不一致（例如刚重启过）。
            CommandGuard.protect(packageName, protect)
            return false
        }
        save(context, updated)
        CommandGuard.protect(packageName, protect)
        return true
    }

    /** 进程启动时恢复到守卫里。 */
    fun restore(context: Context) {
        CommandGuard.installDynamic(load(context))
    }
}
