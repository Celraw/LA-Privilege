package com.latools.privilege.adb

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.latools.privilege.ui.screen.install.ActivationLogStore
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.AdbMessage
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_MAXDATA
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.AdbProtocol.A_VERSION
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

/**
 * Finds the wireless-debugging ports on the device itself, by scanning loopback.
 *
 * Shizuku finds them over mDNS ([moe.shizuku.manager.adb.AdbMdns]). On Android 16+
 * NSD is gated behind ACCESS_LOCAL_NETWORK, which is a runtime permission: until
 * the user grants it, discovery quietly returns nothing and the pairing service
 * searches forever. Both ports live on 127.0.0.1, so scanning for them directly
 * always works:
 *
 * - the **connect** port speaks plain adb: the client sends `CNXN host::` first,
 *   so a plaintext probe gets a valid adb reply;
 * - the **pairing** port speaks TLS straight away (no adb banner), so a TLS
 *   handshake that completes identifies it. The adb key is used as the client
 *   certificate, exactly like [moe.shizuku.manager.adb.AdbPairingClient] does.
 *
 * ## 为什么要做缓存与并行探测
 *
 * 一次完整的 1..65535 回环扫描在手机上要几百毫秒到两秒，而**同一会话内端口不变**。
 * 原来的实现对"连接端口/配对端口"各扫一遍、配对失败后配对服务再扫一遍 —— 一次激活
 * 最多三轮全端口扫描；找到候选端口后又是串行探测（adb 400ms / TLS 1.5s），
 * 设备上几十个本地监听端口足以把预算耗光，最后返回 null（即使目标就在后面）。
 *
 * 现在：
 *   · 成功过的端口写入本地缓存（10 分钟），下次先校验缓存，命中直接返回；
 *   · 候选端口用固定线程池并发探测，**谁先命中就先返回**，不再串行排队；
 *   · 配对端口只做 TLS 探测（它本来就不回应明文 adb），省掉 400ms 无效等待；
 *   · 扫描线程从 64 降到 24，减少 CPU 峰值与发热。
 */
@RequiresApi(Build.VERSION_CODES.R)
object LocalAdbScanner {

    private const val TAG = "LocalAdbScanner"

    const val HOST = "127.0.0.1"

    private const val FIRST_PORT = 1
    private const val LAST_PORT = 65535

    /** Loopback connects are refused immediately, so this only bounds the weird cases. */
    private const val CONNECT_TIMEOUT_MS = 120

    /** How long a probe may wait for bytes before the port is declared "not it". */
    private const val READ_TIMEOUT_MS = 400

    /** A TLS server that is not the pairing service would fail fast; this bounds a silent one. */
    private const val TLS_TIMEOUT_MS = 800

    /** 24 线程足够扫完 65k 回环端口；64 会明显抬高 CPU 峰值。 */
    private const val SCAN_THREADS = 24

    /** 候选端口并发探测的线程数（设备上通常只有几个到几十个候选）。 */
    private const val PROBE_THREADS = 6

    /** 缓存有效期：无线调试开关/配对状态一变端口就变，10 分钟内校验一次即可。 */
    private const val CACHE_TTL_MS = 10 * 60 * 1000L

    /**
     * 常见 adb 端口：先试这些，命中率最高的路径完全跳过全量扫描。
     * 5037 是本机 adb server，5555 是无线调试/模拟器默认口。
     */
    private val WELL_KNOWN_PORTS = intArrayOf(5037, 5555, 5554, 5585)

    /**
     * 无线调试的随机端口几乎都落在 30000~50000（AOSP 从 ephemeral 段随机分配）。
     * 先扫这一段，再退到全量 1..65535 —— 这是“激活要等好久”的主要原因。
     */
    private const val RANDOM_SCAN_FIRST = 30_000
    private const val RANDOM_SCAN_LAST = 50_000
    private const val FAST_SCAN_THREADS = 64
    private const val FAST_CONNECT_TIMEOUT_MS = 60

    private const val PREFS = "adb_ports"
    private const val KEY_CONNECT = "connect_port"
    private const val KEY_PAIRING = "pairing_port"
    private const val KEY_AT = "saved_at"

    /**
     * The ports of 127.0.0.1 that accept a connection right now.
     *
     * @param skipRange 已经扫过的区间（快路径 30000~50000）。全量兜底时跳过它，
     *   避免同一批 20k 端口在“快扫 + 全扫”里各扫一遍。
     */
    private fun openPorts(deadline: Long, skipRange: IntRange? = null): List<Int> {
        val found = ConcurrentLinkedQueue<Int>()
        val next = AtomicInteger(FIRST_PORT)
        val threads = minOf(SCAN_THREADS, LAST_PORT - FIRST_PORT + 1)
        val done = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)

        repeat(threads) {
            pool.execute {
                try {
                    while (System.currentTimeMillis() < deadline) {
                        val port = next.getAndIncrement()
                        if (port > LAST_PORT) break
                        if (skipRange != null && port in skipRange) continue
                        try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
                                found.add(port)
                            }
                        } catch (e: IOException) {
                            // closed port, which is the normal case
                        }
                    }
                } finally {
                    done.countDown()
                }
            }
        }

        done.await(maxOf(1_000L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
        pool.shutdownNow()
        Log.d(TAG, "open loopback ports: ${found.sorted()}")
        return found.sorted()
    }

    /** 只扫一段端口：用于“先扫无线调试常用段”的快路径。 */
    private fun openPortsRange(
        first: Int,
        last: Int,
        deadline: Long,
        threads: Int = FAST_SCAN_THREADS,
        connectTimeoutMs: Int = FAST_CONNECT_TIMEOUT_MS,
    ): List<Int> {
        val found = ConcurrentLinkedQueue<Int>()
        val next = AtomicInteger(first)
        val count = minOf(threads, last - first + 1)
        val done = CountDownLatch(count)
        val pool = Executors.newFixedThreadPool(count)
        repeat(count) {
            pool.execute {
                try {
                    while (System.currentTimeMillis() < deadline) {
                        val port = next.getAndIncrement()
                        if (port > last) break
                        try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(HOST, port), connectTimeoutMs)
                                found.add(port)
                            }
                        } catch (_: IOException) {
                        }
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        done.await(maxOf(300L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
        pool.shutdownNow()
        return found.sorted()
    }

    /**
     * 并发探测候选端口，**第一个命中即返回**。
     *
     * @param minBudgetMs 至少留给探测的预算：扫描可能把时间吃光，
     *   但"已经找到监听端口却没时间验证"是最糟的失败方式
     */
    private fun probeFirst(
        candidates: List<Int>,
        deadline: Long,
        minBudgetMs: Long,
        probe: (Int) -> Boolean,
    ): Int? {
        if (candidates.isEmpty()) return null
        val budget = maxOf(deadline - System.currentTimeMillis(), minBudgetMs)
        val result = AtomicReference<Int?>(null)
        val latch = CountDownLatch(1)
        // 所有探测都跑完的计数：没有命中时用它提前返回，不再傻等满 minBudgetMs。
        val done = CountDownLatch(candidates.size)
        val pool = Executors.newFixedThreadPool(minOf(PROBE_THREADS, candidates.size))
        try {
            candidates.forEach { port ->
                pool.execute {
                    try {
                        if (result.get() != null) return@execute
                        if (runCatching { probe(port) }.getOrDefault(false)) {
                            result.compareAndSet(null, port)
                            latch.countDown()
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            val started = System.currentTimeMillis()
            val hit = latch.await(budget, TimeUnit.MILLISECONDS)
            if (!hit) {
                // 命中回调没来：等所有探测结束（最多剩余预算），避免固定多等 2~3 秒。
                val remaining = maxOf(1L, budget - (System.currentTimeMillis() - started))
                done.await(remaining, TimeUnit.MILLISECONDS)
            }
            return result.get()
        } finally {
            pool.shutdownNow()
        }
    }

    private fun saved(context: Context, key: String): Triple<Int, Long, Boolean>? = runCatching {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val port = p.getInt(key, 0)
        val at = p.getLong(KEY_AT, 0L)
        if (port <= 0) null else Triple(port, at, System.currentTimeMillis() - at < CACHE_TTL_MS)
    }.getOrNull()

    /** 端口变了（无线调试重开）时清掉缓存，强制下一次全量扫描。 */
    fun clearCache(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().apply()
        }
    }

    private fun save(context: Context, key: String, port: Int) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(key, port).putLong(KEY_AT, System.currentTimeMillis()).apply()
        }
    }

    /**
     * The wireless-debugging connect port: it answers the plaintext adb handshake
     * `AdbClient` starts with.
     */
    fun findConnectPort(context: Context, deadlineMs: Long = 15_000L): Int? {
        val startedAt = System.currentTimeMillis()

        // ① 缓存端口：**不看 TTL**，能用就立刻返回。
        //    端口在无线调试开着的时候通常不变；之前 10 分钟 TTL 一过就全量扫描，
        //    正是“过一会儿再点激活要等好久”的根因。
        saved(context, KEY_CONNECT)?.let { (port, _, _) ->
            if (speaksAdb(port)) {
                Log.i(TAG, "adb connect port from cache: $port (${System.currentTimeMillis() - startedAt}ms)")
                ActivationLogStore.append("端口", "连接端口缓存命中：$port")
                save(context, KEY_CONNECT, port)
                return port
            }
        }

        // ② 已知端口
        for (port in WELL_KNOWN_PORTS) {
            if (speaksAdb(port)) {
                Log.i(TAG, "adb connect port is $port (well-known)")
                ActivationLogStore.append("端口", "常见端口命中：$port")
                save(context, KEY_CONNECT, port)
                return port
            }
        }

        val deadline = System.currentTimeMillis() + deadlineMs

        // ③ 无线调试随机端口常用段（快路径）
        val fastCandidates = openPortsRange(RANDOM_SCAN_FIRST, RANDOM_SCAN_LAST, deadline)
        val fastPort = probeFirst(fastCandidates, deadline, minBudgetMs = 2_000L) { speaksAdb(it) }
        if (fastPort != null) {
            Log.i(TAG, "adb connect port is $fastPort (random range, ${System.currentTimeMillis() - startedAt}ms)")
            ActivationLogStore.append("端口", "随机端口段命中连接端口：$fastPort")
            save(context, KEY_CONNECT, fastPort)
            return fastPort
        }

        // ④ 全量兜底（跳过已经扫过的随机端口段，避免重复 20k 次 connect）
        val candidates = openPorts(deadline, RANDOM_SCAN_FIRST..RANDOM_SCAN_LAST)
        val port = probeFirst(candidates, deadline, minBudgetMs = 2_000L) { speaksAdb(it) }
        if (port != null) {
            Log.i(TAG, "adb connect port is $port (full scan, ${System.currentTimeMillis() - startedAt}ms)")
            ActivationLogStore.append("端口", "全量扫描命中连接端口：$port")
            save(context, KEY_CONNECT, port)
        } else {
            Log.w(TAG, "adb connect port not found after ${System.currentTimeMillis() - startedAt}ms")
            ActivationLogStore.append("端口", "未找到连接端口（已扫 ${System.currentTimeMillis() - startedAt}ms）")
        }
        return port
    }

    /**
     * The pairing port the system opens while "Pair device with pairing code" is
     * showing. The key is needed because the pairing service asks for a client
     * certificate during the TLS handshake.
     */
    fun findPairingPort(context: Context, key: AdbKey, deadlineMs: Long = 15_000L): Int? {
        saved(context, KEY_PAIRING)?.let { (port, _, fresh) ->
            if (fresh && speaksTls(port, key)) {
                Log.i(TAG, "wireless debugging pairing port from cache: $port")
                ActivationLogStore.append("配对", "配对端口缓存命中：$port")
                return port
            }
        }

        val deadline = System.currentTimeMillis() + deadlineMs

        /*
         * 配对端口和连接端口一样，通常落在 30000~50000 的 ephemeral 段。
         * 原来配对直接全量扫 1..65535，而连接端口有快路径 —— 一次配对要多花
         * 几百毫秒到两秒，正是“点配对后一直转圈”的主要来源。
         */
        val fastCandidates = openPortsRange(RANDOM_SCAN_FIRST, RANDOM_SCAN_LAST, deadline)
        val fastPort = probeFirst(fastCandidates, deadline, minBudgetMs = 3_000L) { speaksTls(it, key) }
        if (fastPort != null) {
            Log.i(TAG, "wireless debugging pairing port is $fastPort (random range)")
            ActivationLogStore.append("配对", "随机端口段命中配对端口：$fastPort")
            save(context, KEY_PAIRING, fastPort)
            return fastPort
        }

        val candidates = openPorts(deadline, RANDOM_SCAN_FIRST..RANDOM_SCAN_LAST)
        // 配对端口是纯 TLS：不再先做 400ms 的明文 adb 探测
        val port = probeFirst(candidates, deadline, minBudgetMs = 3_000L) { speaksTls(it, key) }
        if (port != null) {
            Log.i(TAG, "wireless debugging pairing port is $port (full scan)")
            ActivationLogStore.append("配对", "全量扫描命中配对端口：$port")
            save(context, KEY_PAIRING, port)
        }
        return port
    }

    /** Plaintext adb: send `CNXN host::` and look for a valid reply header. */
    private fun speaksAdb(port: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            socket.tcpNoDelay = true

            socket.getOutputStream().write(
                AdbMessage(A_CNXN, A_VERSION, A_MAXDATA, "host::").toByteArray()
            )
            socket.getOutputStream().flush()

            val header = ByteArray(AdbMessage.HEADER_LENGTH)
            DataInputStream(socket.getInputStream()).readFully(header)

            val reply = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).int
            reply == A_CNXN || reply == A_AUTH || reply == A_STLS
        }
    }.getOrDefault(false)

    /** The pairing service is a TLS server; the adb key is its client certificate. */
    private fun speaksTls(port: Int, key: AdbKey): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = TLS_TIMEOUT_MS
            socket.tcpNoDelay = true

            val tls = key.sslContext.socketFactory.createSocket(socket, HOST, port, true) as SSLSocket
            tls.soTimeout = TLS_TIMEOUT_MS
            tls.startHandshake()
            true
        }
    }.getOrDefault(false)
}
