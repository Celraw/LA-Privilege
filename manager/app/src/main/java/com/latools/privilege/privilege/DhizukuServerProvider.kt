package com.latools.privilege.privilege

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.RemoteException
import android.util.Log
import androidx.core.os.bundleOf
import com.latools.privilege.family.FamilyRegistry
import com.latools.privilege.grant.GrantStore
import com.latools.privilege.server.BlockedEventNotifier
import com.latools.privilege.server.CommandGuard
import com.rosan.dhizuku.aidl.IDhizukuClient
import com.rosan.dhizuku.aidl.IDhizukuRemoteProcess
import com.rosan.dhizuku.aidl.IDhizukuUserServiceConnection
import com.rosan.dhizuku.server_api.DhizukuProvider
import com.rosan.dhizuku.server_api.DhizukuService
import rikka.shizuku.server.ServerConstants

/**
 * Official Dhizuku provider contract exposed by this device-owner app.
 *
 * 除了"当原版 Dhizuku 的替代品"之外，本类还承担一件事：**服务端进程 → 模块进程的
 * 事件投递**（拦截发生时服务端没有 Context，弹不出浮层，见 [BlockedEventNotifier]）。
 */
class DhizukuServerProvider : DhizukuProvider() {

    /**
     * 无条件打点。
     *
     * ⚠️ 排查用，别删得太早：客户端（工具箱）在 `Dhizuku.init()` 内部
     * **把异常全部吞掉**，失败时既不抛也不打日志，外部完全看不出它有没有
     * 走到这里。所以"provider 有没有被实例化"只能由这一侧主动记录。
     *
     * 判断依据：
     *   · 有这条日志 → 客户端确实连上来了，问题在授权判定（看
     *     `LaDhizukuService.checkCallingPermission` 那三个值）
     *   · 没有这条日志 → 客户端**根本没找到本 provider**，
     *     问题在 authority / 包可见性 / 它自己缓存的失败状态
     */
    override fun onCreate(): Boolean {
        // 不打印 authority：ContentProvider 没有公开的 authority 属性
        // （只有受保护的 getAuthority()）。authority 是编译期常量，
        // 看清单即可，运行期打它没有增量信息。
        Log.i(TAG, "onCreate: Dhizuku provider instantiated")
        return super.onCreate()
    }

    /**
     * 服务端进程投递"已阻止此威胁"事件用的入口。
     *
     * 为什么复用这个 provider 而不是新加一个：它的 authority 已经在清单里导出、
     * 且**模块进程没启动时系统会为这次调用冷启动模块** —— 这正是要的"唤起"效果。
     * 复用一个已存在的导出组件，比增加一个新的对外面更小。
     *
     * 其它 method 一律交给 [DhizukuProvider] 自己处理（Dhizuku 客户端协议走 "client"）。
     */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == ServerConstants.METHOD_BLOCKED_EVENT) {
            val ctx = context
            val target = extras?.getString(ServerConstants.EXTRA_BLOCKED_TARGET).orEmpty()
            val command = extras?.getString(ServerConstants.EXTRA_BLOCKED_COMMAND).orEmpty()
            val uid = extras?.getInt(ServerConstants.EXTRA_BLOCKED_UID, -1) ?: -1
            val caller = extras?.getString(ServerConstants.EXTRA_BLOCKED_CALLER)

            Log.i(TAG, "blocked event from server: target=$target caller=${caller ?: "uid=$uid"}")
            if (ctx != null) {
                BlockedEventNotifier.deliverLocally(ctx, target, command, uid, caller)
                return bundleOf(EXTRA_DELIVERED to true)
            }
            return bundleOf(EXTRA_DELIVERED to false)
        }
        return super.call(method, arg, extras)
    }

    override fun onCreateService(client: IDhizukuClient): DhizukuService {
        Log.i(TAG, "onCreateService: client connected")
        return LaDhizukuService(requireNotNull(context), client)
    }

    private companion object {
        const val TAG = "LA-DhizukuProvider"
        const val EXTRA_DELIVERED = "delivered"
    }
}

internal class LaDhizukuService(
    context: Context,
    client: IDhizukuClient,
) : DhizukuService(context, DeviceOwnerManager.adminComponent, client) {

    override fun getVersionName(): String = "LA Privilege (Dhizuku 2.6 compatible)"

    /**
     * 权限判定 —— 这里是 Dhizuku 兼容层的**唯一闸门**。
     *
     * ## 为什么要把三个值都打出来
     *
     * 排查"授权了但仍显示未授权"时，只有三种可能，而返回值 `false` 对三者一视同仁：
     *
     *   1. `isDeviceOwner == false`  → 本应用不是设备所有者（激活没成功或被清掉）
     *   2. `isGranted == false`      → 授权列表里没有这个 uid（授权没写进去）
     *   3. 前两者都 true，却仍被拒   → 说明调用方 uid 与授权时的 uid 不同源
     *                                  （多用户 / 应用分身 / 调用方拿错了 uid）
     *
     * 上一轮就是卡在分不清这三者上，来回改了 authority、权限定义两处，
     * 最后靠读 shared_prefs 才排除掉第 2 种。日志里直接给出这三个值，
     * 下次一眼就能定位，不必再翻存储。
     */
    override fun checkCallingPermission(func: String?, callingUid: Int, callingPid: Int): Boolean {
        val isOwner = DeviceOwnerManager.isDeviceOwner
        val isGranted = GrantStore(mContext).isGranted(callingUid, PrivilegeBackend.DHIZUKU)
        val pkg = runCatching {
            mContext.packageManager.getPackagesForUid(callingUid)?.firstOrNull()
        }.getOrNull()

        Log.i(
            TAG,
            "checkCallingPermission func=$func uid=$callingUid pkg=$pkg " +
                "isDeviceOwner=$isOwner isGranted=$isGranted -> ${isOwner && isGranted}",
        )
        return isOwner && isGranted
    }

    /**
     * Dhizuku 协议的 `newProcess` —— **同样要过命令守卫**。
     *
     * ## 不覆写会漏掉什么
     *
     * `CommandGuard` 原先只接在 Shizuku 服务端的 `Service.newProcess()` 上。
     * 但 Dhizuku 是一条**完全独立的执行通道**：拿到 Dhizuku 授权的应用调
     * `Dhizuku.newProcess("am force-stop com.latools.app")`，命令由本类所在的进程
     * 以设备所有者身份直接 fork 出去 —— 那条路径上原本没有任何拦截。
     *
     * 这与 Shizuku 侧"UserService 绕过 newProcess 守卫"是同一类问题：
     * **每一条能执行命令的出口都必须各自设防**，不能假设"反正会在某个统一入口被拦"。
     *
     * 调用方 uid 在这里显式传给守卫：本方法运行在处理 Binder 事务的线程上，
     * `Binder.getCallingUid()` 就是真实调用方（对比 `execAsync` 把执行搬到协程后
     * 就只能拿到"我们自己"）。
     */
    @Throws(RemoteException::class)
    override fun remoteProcess(
        args: Array<String>?,
        env: Array<String>?,
        dir: String?,
    ): IDhizukuRemoteProcess {
        args?.let { CommandGuard.check(it, Binder.getCallingUid()) }
        return super.remoteProcess(args, env, dir)
    }

    /**
     * 自建用户服务：把**对方的代码**加载进本进程。
     *
     * ## 为什么默认拒绝
     *
     * 一旦放行，对方在这个进程里能做什么，模块完全看不见 —— 包括直接调用
     * `remoteProcess` 而以"本进程自己"的身份通过命令守卫的豁免判定
     * （守卫的"自己人豁免"按 uid 判，而它们此刻就是我们）。
     * 这与 Shizuku 侧 `bindUserService` 是同一个风险，所以采用同一套规则：
     *
     *   · 同签名家族 → 放行（是我们自己的代码）；
     *   · 其它应用 → 必须由用户在授权页单独打开「完全信任」；
     *   · 否则拒绝 + 弹「已阻止此威胁」。
     */
    @Throws(RemoteException::class)
    override fun bindUserService(
        connection: IDhizukuUserServiceConnection?,
        options: Bundle?,
    ) {
        val uid = Binder.getCallingUid()
        val packageName = runCatching {
            mContext.packageManager.getPackagesForUid(uid)?.firstOrNull()
        }.getOrNull()

        val family = FamilyRegistry.isFamily(mContext, packageName)
        val trusted = runCatching { GrantStore(mContext).isTrusted(uid) }.getOrDefault(false)
        if (family || trusted) {
            super.bindUserService(connection, options)
            return
        }

        Log.w(TAG, "deny bindUserService for uid=$uid pkg=$packageName (not family, not trusted)")
        BlockedEventNotifier.notify(
            target = ServerConstants.TOOLBOX_APPLICATION_ID,
            command = "尝试通过 Dhizuku 自建用户服务（未获「完全信任」，已拒绝）",
            uid = uid,
            caller = packageName,
        )
        throw SecurityException(
            "Privilege Denial: 拒绝为 ${packageName ?: "uid=$uid"} 启动 Dhizuku 用户服务：" +
                "本模块默认不允许应用自建用户服务。如确需使用，请在授权页为该应用开启「完全信任」。",
        )
    }

    private companion object {
        const val TAG = "LaDhizukuService"
    }
}
