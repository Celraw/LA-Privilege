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
import com.latools.privilege.privilege.PrivilegeManager
import moe.shizuku.manager.ShizukuSettings
import okhttp3.Cache
import okhttp3.OkHttpClient
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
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
        registerPrivilegeListeners()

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
     * Shizuku is a separate app that can start and stop at any time, so the
     * cached status has to follow its binder and its permission grant.
     */
    private fun registerPrivilegeListeners() {
        runCatching {
            Shizuku.addBinderReceivedListener {
                PrivilegeManager.refresh()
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
