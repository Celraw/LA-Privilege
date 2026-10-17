package com.latools.privilege.server

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import rikka.hidden.compat.ActivityManagerApis
import rikka.shizuku.server.ServerConstants
import rikka.shizuku.server.api.IContentProviderUtils

/**
 * 把"拦截了一次针对受保护应用的操作"这件事送到**模块应用进程**，由它弹浮层。
 *
 * ## 为什么要分两条投递通道
 *
 * 拦截发生在两个进程里（见 CommandGuard 的说明）：
 *
 * ```
 * 服务端进程 uid 2000（app_process）      应用进程（本模块）
 *   └ SignatureGuard / newProcess            ├ PrivilegeService.guardCommand
 *                                            └ PrivilegeManager.exec
 * ```
 *
 * 应用进程有 Context：一条显式广播就够了（`BlockedEventReceiver` 拉起浮层）。
 *
 * 服务端进程**没有 Context**：`sendBroadcast` 无从谈起，而且它也不能启动 Activity
 * （没有 ActivityThread、没有任务栈）。所以走模块**导出的 ContentProvider**：
 * `getContentProviderExternal` + `call("blockedEvent")`。这条通道在本仓库里
 * 已经被验证过（`ShizukuService.sendBinderToUserApp` 用同一套 API 推 binder），
 * 而且顺带解决了另一件事 —— **模块进程没启动时，系统会为这次调用冷启动它**。
 *
 * ## 为什么必须两条都通
 *
 * 只有应用进程那条通的话，服务端拦下的攻击会是**静默**的：命令确实被拒了
 * （异常照抛），但用户什么都看不到。而"值得拦下来的攻击"恰恰是最需要让用户
 * 知道的那一类 —— 静默拦截等于把告警能力浪费掉。
 *
 * ## 绝不抛异常
 *
 * 调用方在拦截路径上，紧接着就要抛 `SecurityException`。这里再抛会把真正的
 * 拒绝原因盖掉，攻击方看到的错误变成误导性的信息。
 */
object BlockedEventNotifier {

    private const val TAG = "BlockedEventNotifier"

    /**
     * 同一调用方的去重窗口。
     *
     * ## 为什么必须去重（两个独立的理由）
     *
     * 1. **同一次攻击会走两个入口**：`checkUserServiceCaller()` 先调 `check()`，
     *    签名不符时两处各自发一次通知 —— 不去重就是连续弹两个窗。
     * 2. **病毒会反复尝试**：被拒一次不代表它停手，实测中攻击测试件一秒内重试 5 次。
     *    不去重会把用户界面刷爆，用户最后会连"告警"本身一起忽略掉。
     *
     * 窗口取 5 秒：足够把同一次攻击的多条通知合成一条，又不会把"过一会儿又来一次"
     * 的独立攻击也吞掉。
     */
    private const val DEDUP_WINDOW_MILLIS = 5_000L

    private val lastNotifyAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * 发送一次拦截通知。
     *
     * @param target 被针对的受保护包名
     * @param command 被拦截的动作描述（**必须如实描述**，不要伪造一条命令）
     * @param uid 调用方 uid（-1 表示取不到）
     * @param caller 调用方包名；为 null 表示经 UserService 转发、无法归因
     */
    fun notify(target: String, command: String, uid: Int, caller: String?) {
        // 去重键用包名（拿不到则退化成 uid）：同一次攻击的多个入口归为一条。
        val key = caller ?: "uid:$uid"
        val now = System.currentTimeMillis()
        val previous = lastNotifyAt[key]
        if (previous != null && now - previous < DEDUP_WINDOW_MILLIS) {
            Log.i(TAG, "suppressed duplicate blocked event for $key")
            return
        }
        lastNotifyAt[key] = now

        // 顺手清理过期条目，避免长时间运行后 map 无限增长。
        if (lastNotifyAt.size > 64) {
            runCatching {
                lastNotifyAt.entries.removeAll { now - it.value > DEDUP_WINDOW_MILLIS }
            }
        }

        val app = currentApplication()
        if (app != null) {
            val delivered = runCatching {
                app.sendBroadcast(buildIntent(target, command, uid, caller))
                true
            }.getOrDefault(false)
            Log.i(TAG, "blocked event via broadcast=$delivered target=$target caller=${caller ?: "uid=$uid"}")
            return
        }

        val delivered = relayThroughProvider(target, command, uid, caller)
        if (!delivered) {
            Log.w(
                TAG,
                "cannot deliver blocked event (interception itself already applied) " +
                    "target=$target caller=${caller ?: "uid=$uid"}",
            )
        }
    }

    /**
     * 应用进程内投递：直接把 intent 交给 [com.latools.privilege.receiver.BlockedEventReceiver]。
     *
     * 由服务端那条 provider 通道在应用进程里调用（provider 有 Context），
     * 走广播而不是直接 `startActivity`，是为了让"后台启动被拒绝"这类情况
     * 只在一处处理（见 Receiver）。
     */
    fun deliverLocally(context: Context, target: String, command: String, uid: Int, caller: String?) {
        runCatching { context.sendBroadcast(buildIntent(target, command, uid, caller)) }
            .onFailure { Log.w(TAG, "cannot send blocked broadcast", it) }
    }

    /**
     * 归因文案 —— 把 uid 翻译成用户能看懂的一行。
     *
     * 抽成独立函数是为了让弹窗和日志共用同一套措辞，避免两处说法不一致。
     */
    fun attribution(caller: String?, uid: Int): String = when {
        caller != null -> caller
        uid == 2000 -> "无法确定（经 shell 服务转发，uid=2000）"
        /*
         * uid=0 保留：本模块**不要求也不使用 root**，但如果用户自己用 root 启动了
         * Shizuku（那是 Shizuku 的能力，不是我们的），命令确实会以 uid=0 执行。
         * 这种情况下如实说明比编一个"未知来源"更有用 —— 排查时能立刻看出
         * "这条是被 root 身份代跑的"，而不是怀疑模块自己有隐藏的提权路径。
         */
        uid == 0 -> "无法确定（经 root 转发，uid=0）"
        uid > 0 -> "无法确定（uid=$uid）"
        else -> "无法确定"
    }

    // ---------------------------------------------------------------- 内部

    private fun buildIntent(target: String, command: String, uid: Int, caller: String?): Intent =
        Intent(ServerConstants.ACTION_BLOCKED).apply {
            // 显式包名：只投给本模块，别的应用既收不到、也发不了（Receiver 不导出）。
            setPackage(ServerConstants.MANAGER_APPLICATION_ID)
            putExtra(ServerConstants.EXTRA_BLOCKED_TARGET, target)
            putExtra(ServerConstants.EXTRA_BLOCKED_COMMAND, command)
            putExtra(ServerConstants.EXTRA_BLOCKED_UID, uid)
            putExtra(ServerConstants.EXTRA_BLOCKED_CALLER, caller)
        }

    /**
     * 本进程有没有 Application —— 也就是"我是在应用进程还是服务端进程"。
     *
     * ⚠️ 服务端（`app_process` 启动）里 `currentApplication()` 返回 **null**，
     * 这一点在本仓库的 SignatureGuard 里已经实测确认过（那里踩的坑正是"以为能拿到"）。
     * 所以这里把 null 当成正常分支，而不是异常。
     */
    private fun currentApplication(): android.app.Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? android.app.Application
    }.getOrNull()

    /**
     * 服务端进程的投递通道：拿模块导出 provider 的 IContentProvider，调
     * [ServerConstants.METHOD_BLOCKED_EVENT]。
     *
     * @return true 表示调用没有抛异常（provider 侧会把事件转成广播）。
     */
    private fun relayThroughProvider(
        target: String,
        command: String,
        uid: Int,
        caller: String?,
    ): Boolean = runCatching {
        val authority = ServerConstants.MANAGER_APPLICATION_ID + ServerConstants.PROVIDER_AUTHORITY_SUFFIX
        val provider = ActivityManagerApis.getContentProviderExternal(authority, USER_ID, null, authority)
            ?: return@runCatching false

        try {
            val extras = Bundle().apply {
                putString(ServerConstants.EXTRA_BLOCKED_TARGET, target)
                putString(ServerConstants.EXTRA_BLOCKED_COMMAND, command)
                putInt(ServerConstants.EXTRA_BLOCKED_UID, uid)
                putString(ServerConstants.EXTRA_BLOCKED_CALLER, caller)
            }
            IContentProviderUtils.callCompat(
                provider,
                null,
                authority,
                ServerConstants.METHOD_BLOCKED_EVENT,
                null,
                extras,
            )
            Log.i(TAG, "blocked event relayed through provider: target=$target")
            true
        } finally {
            runCatching { ActivityManagerApis.removeContentProviderExternal(authority, null) }
        }
    }.getOrElse {
        Log.w(TAG, "provider relay failed", it)
        false
    }

    /** 模块与家族应用都只装在主用户下（与 SignatureGuard / CommandGuard 一致）。 */
    private const val USER_ID = 0
}
