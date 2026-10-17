package com.latools.privilege.server

import android.content.Context
import android.util.Log

/**
 * 「静默唤醒」令牌的模块侧存储。
 *
 * ## 令牌从哪来
 *
 * 由 LA 工具箱在运行时随机生成（每次安装唯一），经 [LaToolsService.setWakeToken]
 * 交给模块 —— 那条通道逐调用做签名校验，所以只有同签名的工具箱能写入。
 *
 * **不在任何 APK 里硬编码**：这是本方案相对"双端硬编码密钥"的关键优势 ——
 * 反编译拿不到令牌，且一台设备上的令牌不影响其它设备。
 *
 * ## 它用在哪
 *
 * 模块的看护脚本（uid 2000）在"拉活工具箱"时执行：
 * ```
 * content call --uri content://com.latools.app.wake --method wake --arg <令牌>
 * ```
 * 工具箱的 Provider 会校验「uid=2000 + 令牌」两个因子。
 */
internal object WakeTokenStore {

    private const val TAG = "WakeTokenStore"
    private const val PREFS = "wake_token"
    private const val KEY_TOKEN = "token"

    fun save(context: Context, token: String): Boolean = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TOKEN, token)
            .commit()
    }.getOrDefault(false)

    fun load(context: Context): String? = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TOKEN, null)
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * 令牌是否已就绪。
     *
     * 看护脚本据此决定"用静默唤醒还是退回 am start"：
     * 令牌没交换过（例如模块先装、工具箱还没跑起来）时不能盲目调用 ——
     * 那会每次都失败，而失败信息在脚本里是静默的。
     */
    fun isReady(context: Context): Boolean = load(context) != null

    fun clear(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_TOKEN)
                .apply()
        }.onFailure { Log.w(TAG, "cannot clear wake token", it) }
    }
}
