package com.latools.privilege.adb

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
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
    private const val TLS_TIMEOUT_MS = 1_500

    private const val SCAN_THREADS = 64

    /** The ports of 127.0.0.1 that accept a connection right now. */
    private fun openPorts(deadline: Long): List<Int> {        val found = ConcurrentLinkedQueue<Int>()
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

        done.await(deadline - System.currentTimeMillis() + 1_000, TimeUnit.MILLISECONDS)
        pool.shutdownNow()
        Log.d(TAG, "open loopback ports: ${found.sorted()}")
        return found.sorted()
    }

    /**
     * The wireless-debugging connect port: it answers the plaintext adb handshake
     * `AdbClient` starts with.
     */
    fun findConnectPort(deadlineMs: Long = 15_000L): Int? {
        val deadline = System.currentTimeMillis() + deadlineMs
        for (port in openPorts(deadline)) {
            if (System.currentTimeMillis() >= deadline) break
            if (speaksAdb(port)) {
                Log.i(TAG, "adb connect port is $port")
                return port
            }
        }
        return null
    }
    /**
     * The pairing port the system opens while "Pair device with pairing code" is
     * showing. The key is needed because the pairing service asks for a client
     * certificate during the TLS handshake.
     */
    fun findPairingPort(key: AdbKey, deadlineMs: Long = 15_000L): Int? {
        val deadline = System.currentTimeMillis() + deadlineMs
        for (port in openPorts(deadline)) {
            if (System.currentTimeMillis() >= deadline) break
            if (speaksAdb(port)) {
                Log.d(TAG, "$port is the adb connect port")
                continue
            }
            if (speaksTls(port, key)) {
                Log.i(TAG, "wireless debugging pairing port is $port")
                return port
            }
            Log.d(TAG, "$port is neither adb nor a TLS pairing service")
        }
        return null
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
