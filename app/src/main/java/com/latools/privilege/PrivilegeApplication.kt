package com.latools.privilege

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.system.Os
import android.util.Log
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.latools.privilege.data.repository.SettingsRepositoryImpl
import com.latools.privilege.family.FamilyPolicy
import com.latools.privilege.family.FamilyRegistry
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.ResurrectionScheduler
import com.latools.privilege.server.CommandAudit
import com.latools.privilege.server.CommandGuard
import com.latools.privilege.server.ProtectionStore
import com.latools.privilege.server.TrustedPackageStore
import moe.shizuku.manager.ShizukuSettings
import okhttp3.Cache
import okhttp3.OkHttpClient
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ServerConstants
import java.io.File
import java.util.Locale

lateinit var privilegeApp: PrivilegeApplication

/**
 * Application entry point.
 *
 * It boots the [PrivilegeManager] (Shizuku + Dhizuku backends) and keeps the
 * cached privilege status fresh by reacting to Shizuku binder and permission
 * events. There is no root service, no JNI supercall and no kernel module.
 */
class PrivilegeApplication : Application(), ViewModelStoreOwner {

    companion object {
        private const val TAG = "PrivilegeApplication"

        init {
            // Shizuku's own application does exactly this, and the wireless
            // pairing needs it: Conscrypt.exportKeyingMaterial (the key material
            // the pairing handshake derives from the TLS session) is a hidden
            // CORE-PLATFORM-API, so without a blanket exemption it resolves to
            // NoSuchMethodError even though the method is present.
            if (Build.VERSION.SDK_INT >= 28) {
                HiddenApiBypass.setHiddenApiExemptions("")
            }

            // Shizuku preloads the pairing library for the same reason it does:
            // its JNI_OnLoad registers the native pairing bindings.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { System.loadLibrary("adb") }
                    .onFailure { Log.w(TAG, "cannot preload libadb.so", it) }
            }
        }

        fun setEnableOnBackInvokedCallback(appInfo: ApplicationInfo, enable: Boolean) {
            runCatching {
                val applicationInfoClass = ApplicationInfo::class.java
                val method = applicationInfoClass.getDeclaredMethod(
                    "setEnableOnBackInvokedCallback",
                    Boolean::class.javaPrimitiveType
                )
                method.isAccessible = true
                method.invoke(appInfo, enable)
            }
        }
    }

    lateinit var okhttpClient: OkHttpClient
    private val appViewModelStore by lazy { ViewModelStore() }

    private fun isUserUnlocked(): Boolean =
        getSystemService(UserManager::class.java)?.isUserUnlocked == true

    override fun onCreate() {
        /*
         * 低版本崩溃自愈：悬浮底栏需要 Android 13+，旧设备上曾打开过这个开关的
         * 用户会一启动就崩（值已落盘，进不去设置页）。这里在组合之前先把值清掉。
         */
        runCatching {
            if (com.latools.privilege.data.repository.SettingsRepositoryImpl()
                    .sanitizeUnsupportedFloatingBar()
            ) {
                Log.w(TAG, "floating bottom bar disabled: unsupported on API " + Build.VERSION.SDK_INT)
            }
        }
        super.onCreate()
        privilegeApp = this

        if (!isUserUnlocked()) {
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val enable = SettingsRepositoryImpl().enablePredictiveBack
            HiddenApiBypass.addHiddenApiExemptions("Landroid/content/pm/ApplicationInfo;->setEnableOnBackInvokedCallback")
            setEnableOnBackInvokedCallback(applicationInfo, enable)
        }

        PrivilegeManager.init(this)
        // 命令审计：谁、在哪个通道、执行了什么。文件落在应用外部私有目录，adb 可读。
        CommandAudit.init(this)
        installGuards()
        registerPrivilegeListeners()

        // 「同签名家族默认高权限」是一次**物化**：把策略写进服务端授权记录 + 本地存储。
        // 服务端进程读不到应用私有 prefs，所以不能等它自己去算（见 FamilyPolicy 的注释）。
        // 放在启动时同步一次是必须的：服务端记录可能因为重装/清理被重置。
        FamilyPolicy.requestSync(this, "app-start")

        // 系统级兜底（闹钟 + 持久化任务）在每次启动时都武装一次：
        // 它不需要后端就能工作，是"应用被系统清掉"这一类场景里成本最低的一层。
        ResurrectionScheduler.arm(this)

        // Shizuku's settings store holds the wireless-debugging adb key, so the
        // ported pairing service and the activation path must share it.
        ShizukuSettings.initialize(this)

        val webroot = File(dataDir, "webroot")
        if (!webroot.exists()) {
            webroot.mkdirs()
        }

        // Provide a working env for libraries that rely on temp_dir()
        Os.setenv("TMPDIR", cacheDir.absolutePath, true)

        okhttpClient =
            OkHttpClient.Builder().cache(Cache(File(cacheDir, "okhttp"), 10 * 1024 * 1024))
                .addInterceptor { chain ->
                    chain.proceed(
                        chain.request().newBuilder()
                            .header("User-Agent", "LAToolsPrivilege/${BuildConfig.VERSION_CODE}")
                            .header("Accept-Language", Locale.getDefault().toLanguageTag()).build()
                    )
                }.build()
    }

    /**
     * 在**应用进程**里把命令守卫装起来。
     *
     * ## 为什么必须有这一步（这是一个真实存在过的漏洞）
     *
     * `CommandGuard.init` 原先只在 `ShizukuService.main()`（uid 2000 的 `app_process`
     * 进程）里调用，而拦截的三个调用点里有两个跑在**应用进程**：
     * `PrivilegeManager.exec`（所有第三方命令的唯一收口）与
     * `PrivilegeService.guardCommand`。Kotlin 的 `object` 是每个进程单独一份，
     * 于是应用进程里 `enabled` 一直是默认的 false，那两处拦截**全部直接放行**。
     *
     * 症状极具迷惑性：日志里一条拦截记录都没有，看起来像"判定条件没命中"，
     * 实际是"守卫根本没启用"。所以这里除了装配，还在守卫内部留了
     * "未初始化就告警一次"的痕迹（见 CommandGuard.check）。
     *
     * 家族名单由 [FamilyRegistry]（公开 API + 缓存）算好传入，而不是让守卫
     * 自己用隐藏 `IPackageManager` 再枚举一遍 —— 那是服务端没有 Context 时的
     * 权宜之计，两处各自枚举只会漂移。
     */
    private fun installGuards() {
        runCatching {
            CommandGuard.initFromApp(
                selfPackageName = packageName,
                family = FamilyRegistry.members(this),
                extraProtected = setOf(ServerConstants.TOOLBOX_APPLICATION_ID),
            )
            // 运行时追加的受保护包（LA 工具箱通过专属通道加的）在进程重启后要恢复，
            // 否则"重启一次保护就没了"—— 那种静默失效比没有这个功能更危险。
            ProtectionStore.restore(this)
            /*
             * 「完全信任」名单装进本进程的守卫。
             *
             * 必须紧跟 initFromApp，因为 Kotlin 的 object 每进程一份：
             * 服务端那份由 ShizukuService 初始化时自带，**本进程这份得自己装**。
             * 少这一句，模块应用进程里的命令拦截就会不认识"完全信任"的应用 ——
             * 症状是"服务端放行、应用进程拦"，两边日志对不上。
             */
            TrustedPackageStore.syncFromGrants(this)
        }.onFailure { Log.w(TAG, "cannot install command guard in app process", it) }
    }

    /**
     * Shizuku is a separate app that can start and stop at any time, so the
     * cached status has to follow its binder and its permission grant.
     */
    private fun registerPrivilegeListeners() {
        runCatching {
            Shizuku.addBinderReceivedListener {
                PrivilegeManager.refresh()
                // 服务端刚起来时它自己的授权记录可能是空的，家族策略要重新物化一次。
                FamilyPolicy.requestSync(this, "binder-received")
            }
            Shizuku.addBinderDeadListener {
                PrivilegeManager.refresh()
            }
            Shizuku.addRequestPermissionResultListener { _, grantResult ->
                PrivilegeManager.onShizukuPermissionResult(
                    grantResult == PackageManager.PERMISSION_GRANTED
                )
            }
        }.onFailure { Log.w(TAG, "cannot register Shizuku listeners", it) }
    }

    override val viewModelStore: ViewModelStore
        get() = appViewModelStore
}
