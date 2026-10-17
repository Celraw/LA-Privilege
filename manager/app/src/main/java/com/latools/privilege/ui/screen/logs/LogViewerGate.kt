package com.latools.privilege.ui.screen.logs

import android.content.Context

/**
 * 「运行日志」的解锁闸门：设置 → 关于 → **连点版本号 7 次**。
 *
 * ## 为什么要藏
 *
 * 日志里写着"哪个包、在哪个通道、用什么命令执行过特权操作" ——
 * 这既是**敏感信息**（谁在被谁攻击一目了然），也不该出现在普通用户的日常路径里
 * 被随手点到。用连点 7 次这种约定俗成的"开发者模式"手势，恰好满足：
 * 想找的人知道怎么进，不想找的人不会误入。
 *
 * ## 为什么单独一个 prefs 而不是塞进通用设置
 *
 * 这是"是否已经解锁过隐藏入口"的状态，和主题、动画那些用户偏好不是一类东西；
 * 混在一起容易在重构设置页时被顺手清掉。独立文件 + 独立键名，谁也误伤不到它。
 */
object LogViewerGate {

    private const val PREFS = "latools_privilege_logs"
    private const val KEY_UNLOCKED = "unlocked"

    /** 需要连点的次数（与 Android 开发者选项一致，用户有肌肉记忆）。 */
    const val REQUIRED_TAPS = 7

    fun isUnlocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_UNLOCKED, false)

    fun unlock(context: Context) {
        prefs(context).edit().putBoolean(KEY_UNLOCKED, true).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
