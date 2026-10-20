package com.latools.privilege.data.repository

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.edit
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.latools.privilege.privilegeApp
import com.latools.privilege.ui.UiMode
import java.security.SecureRandom

/** SharedPreferences 文件名 —— 整个模块的设置都存这一个文件。 */
private const val SETTINGS_PREFS = "settings"

/*
 * 这里原先还有 `isSoftRebootPreferred()` 与 `KEY_USE_SOFT_REBOOT`。
 *
 * 它用来决定"装完模块后是软重启还是硬重启"，而本模块装的是 **AxManager 插件** ——
 * 插件装完**不需要重启**（`AxModuleManager.install` 只是把文件铺好并跑 customize 脚本）。
 * 那个函数删掉 `useSoftReboot` 设置项之后就再没有调用方，因此一并删除。
 */
class SettingsRepositoryImpl : SettingsRepository {

    private companion object {
        private const val INTENT_TOKEN_KEY = "intent_token"
        private val secureRandom = SecureRandom()
    }

    private val prefs by lazy {
        privilegeApp.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
    }

    override var uiMode: String
        get() = prefs.getString("ui_mode", UiMode.DEFAULT_VALUE) ?: UiMode.DEFAULT_VALUE
        set(value) = prefs.edit { putString("ui_mode", value) }

    override var checkUpdate: Boolean
        get() = prefs.getBoolean("check_update", true)
        set(value) = prefs.edit { putBoolean("check_update", value) }

    override var checkModuleUpdate: Boolean
        get() = prefs.getBoolean("module_check_update", true)
        set(value) = prefs.edit { putBoolean("module_check_update", value) }

    override var themeMode: Int
        get() = prefs.getInt("color_mode", 0)
        set(value) = prefs.edit { putInt("color_mode", value) }

    override var miuixMonet: Boolean
        get() = prefs.getBoolean("miuix_monet", false)
        set(value) = prefs.edit { putBoolean("miuix_monet", value) }

    override var keyColor: Int
        get() = prefs.getInt("key_color", 0)
        set(value) = prefs.edit { putInt("key_color", value) }

    override var colorStyle: String
        get() = prefs.getString("color_style", PaletteStyle.TonalSpot.name) ?: PaletteStyle.TonalSpot.name
        set(value) = prefs.edit { putString("color_style", value) }

    override var colorSpec: String
        get() = prefs.getString("color_spec", ColorSpec.SpecVersion.SPEC_2025.name) ?: ColorSpec.SpecVersion.SPEC_2025.name
        set(value) = prefs.edit { putString("color_spec", value) }

    override var enablePredictiveBack: Boolean
        get() = prefs.getBoolean("enable_predictive_back", false)
        set(value) = prefs.edit { putBoolean("enable_predictive_back", value) }

    override var enableSwipeDismiss: Boolean
        get() = prefs.getBoolean("enable_swipe_dismiss", true)
        set(value) = prefs.edit { putBoolean("enable_swipe_dismiss", value) }

    override var pagerInterceptionMode: Int
        get() = prefs.getInt("pager_interception_mode", 1)
        set(value) = prefs.edit { putInt("pager_interception_mode", value.coerceIn(0, 2)) }

    override var enableBlur: Boolean
        get() = prefs.getBoolean("enable_blur", false)
        set(value) = prefs.edit { putBoolean("enable_blur", value) }

    override var enableFloatingBottomBar: Boolean
        // 低版本读成关：否则已落盘的 true 会让 App 每次启动都崩在组合阶段
        get() = com.latools.privilege.ui.util.FloatingBarSupport.isSupported() &&
            prefs.getBoolean("enable_floating_bottom_bar", false)
        set(value) = prefs.edit {
            putBoolean(
                "enable_floating_bottom_bar",
                value && com.latools.privilege.ui.util.FloatingBarSupport.isSupported(),
            )
        }

    override var enableFloatingBottomBarBlur: Boolean
        get() = com.latools.privilege.ui.util.FloatingBarSupport.isSupported() &&
            prefs.getBoolean("enable_floating_bottom_bar_blur", false)
        set(value) = prefs.edit {
            putBoolean(
                "enable_floating_bottom_bar_blur",
                value && com.latools.privilege.ui.util.FloatingBarSupport.isSupported(),
            )
        }

    override var enableNavigationBadge: Boolean
        get() = prefs.getBoolean("enable_navigation_badge", true)
        set(value) = prefs.edit { putBoolean("enable_navigation_badge", value) }

    override var navigationRailExpanded: Boolean
        get() = prefs.getBoolean("nav_rail_expanded", false)
        set(value) = prefs.edit { putBoolean("nav_rail_expanded", value) }

    override var pageScale: Float
        get() = prefs.getFloat("page_scale", 1.0f)
        set(value) = prefs.edit { putFloat("page_scale", value) }

    override var moduleDescriptionMaxLines: Int
        get() = prefs.getInt("module_description_max_lines", 4)
        set(value) = prefs.edit { putInt("module_description_max_lines", value) }

    override var enableWebDebugging: Boolean
        get() = prefs.getBoolean("enable_web_debugging", false)
        set(value) = prefs.edit { putBoolean("enable_web_debugging", value) }

    override var moduleSortEnabledFirst: Boolean
        get() = prefs.getBoolean("module_sort_enabled_first", false)
        set(value) = prefs.edit { putBoolean("module_sort_enabled_first", value) }

    override var moduleSortActionFirst: Boolean
        get() = prefs.getBoolean("module_sort_action_first", false)
        set(value) = prefs.edit { putBoolean("module_sort_action_first", value) }

    /*
     * 这里原有 `moduleRepoSortOrder`（在线插件市场的排序方式）。
     * 市场已整体移除（见 Routes.kt 的说明），它唯一的读取方也没了，故一并删除。
     * 顺带解决了 `RepoSort` 这个枚举的引用 —— 那个类型随市场页面一起被删掉了。
     */

    override var superuserShowSystemApps: Boolean
        get() = prefs.getBoolean("show_system_apps", false)
        set(value) = prefs.edit { putBoolean("show_system_apps", value) }

    override var superuserShowOnlyPrimaryUserApps: Boolean
        get() = prefs.getBoolean("show_only_primary_user_apps", false)
        set(value) = prefs.edit { putBoolean("show_only_primary_user_apps", value) }

    override var superuserSortOption: Int
        get() = prefs.getInt("superuser_sort_option", 0)
        set(value) = prefs.edit { putInt("superuser_sort_option", value) }

    // suLogFilters / autoJailbreak / useSoftReboot 三个属性已删除（详见文件末尾的说明）
    override val intentToken: String
        get() {
        val existing = prefs.getString(INTENT_TOKEN_KEY, null)
        if (!existing.isNullOrBlank()) return existing
        val token = ByteArray(32).also(secureRandom::nextBytes)
            .joinToString(separator = "") { "%02x".format(it) }
        prefs.edit { putString(INTENT_TOKEN_KEY, token) }
        return token
    }

    /*
     * ─────────────────────────────────────────────────────────────────────
     *  以下是本次删除的 KernelSU 专属设置实现（连同接口声明一起删）：
     *
     *    suLogFilters / autoJailbreak / useSoftReboot（属性）
     *    getSuCompatStatus / getSuCompatPersistValue / isSuEnabled / setSuEnabled /
     *    setSuCompatModePref / getSuCompatModePref
     *    getKernelUmountStatus / isKernelUmountEnabled / setKernelUmountEnabled
     *    getSelinuxHideStatus / isSelinuxHideEnabled / setSelinuxHideEnabled
     *    getSulogStatus / getSulogPersistValue / setSulogEnabled
     *    getAdbRootStatus / getAdbRootPersistValue / setAdbRootEnabled
     *    isDefaultUmountModules / setDefaultUmountModules / isLkmMode / execKsudFeatureSave
     *
     * 它们全都是"把内核特性开关存进 SharedPreferences"的壳：本模块没有内核模块、
     * 没有 ksud、不碰 SELinux 策略、也不给 adbd 提权，所以这些开关**不影响任何行为**。
     * 逐个 grep 确认零调用方后整批删除（此前它们只在接口/实现/PrivilegeApi 之间转发）。
     *
     * 保留 `intentToken`：它是**真正在用**的（[PrivilegeService] 用它校验请求来源），
     * 与内核无关，只是恰好住在这个文件里。
     * ─────────────────────────────────────────────────────────────────────
     */

    /**
     * 启动时调用：把低版本上历史遗留的悬浮底栏开关强制关掉。
     *
     * 这是"崩溃自愈"：用户之前打开过悬浮底栏、升级后发现 App 一启动就闪退，
     * 这段代码在下一次进程启动时（组合之前）就把值改回 false，让他能重新打开。
     *
     * @return 是否真的改了值（用来记日志）
     */
    fun sanitizeUnsupportedFloatingBar(): Boolean {
        if (com.latools.privilege.ui.util.FloatingBarSupport.isSupported()) return false
        var changed = false
        if (prefs.getBoolean("enable_floating_bottom_bar", false)) {
            prefs.edit { putBoolean("enable_floating_bottom_bar", false) }
            changed = true
        }
        if (prefs.getBoolean("enable_floating_bottom_bar_blur", false)) {
            prefs.edit { putBoolean("enable_floating_bottom_bar_blur", false) }
            changed = true
        }
        return changed
    }
}