package com.latools.privilege.ui.screen.install

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 激活终端日志。
 *
 * 用户点「通过无线调试激活」后进入终端，看到真实的端口发现 / 配对 / 连接 / 启动输出。
 * 之前这些信息只写 logcat，用户只能看到"一直转圈"或一句失败原因 —— 无法判断
 * 是没开无线调试、端口没找到、adb key 不对，还是服务端启动失败。
 *
 * 只保留内存中的最近 [MAX_LINES] 行；不落盘，避免把 adb 路径/端口等信息长期留在设备上。
 */
object ActivationLogStore {

    private const val MAX_LINES = 400
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Synchronized
    fun append(tag: String, message: String) {
        val text = message.trimEnd()
        if (text.isEmpty()) return
        val stamp = timeFormat.format(Date())
        val next = (_lines.value + "[$stamp] [$tag] $text").takeLast(MAX_LINES)
        _lines.value = next
    }

    @Synchronized
    fun clear() {
        _lines.value = emptyList()
    }
}
