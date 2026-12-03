package top.wkbin.taixu.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

/**
 * 系统默认网络发生切换（如 Wi-Fi <-> 5G）或丢失时，主动取消挂死在旧网卡 socket 上的陈旧请求，
 * 避免阻塞等待数分钟读超时（对齐 Twoyi / Mobilerun 的 `abortLlmCallsOnNetworkChange`）。
 */
class NetworkSwitchedIOException(
    message: String = DEFAULT_MESSAGE,
    cause: Throwable? = null,
) : IOException(message, cause) {
    companion object {
        const val DEFAULT_MESSAGE = "检测到系统默认网络切换，已主动中断旧连接以在新网络快速重连"
    }
}

class InFlightLlmCallTracker {
    class TrackedCallHandle internal constructor(val call: Call) {
        @Volatile
        var wasAbortedByNetworkSwitch: Boolean = false
            internal set
    }

    private val activeCalls = ConcurrentHashMap.newKeySet<TrackedCallHandle>()
    private val lock = Any()
    private var lastNetworkKey: String? = null

    fun isExemptHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        return host.trim().lowercase() in LOOPBACK_HOSTS
    }

    fun register(call: Call): TrackedCallHandle? {
        if (isExemptHost(call.request().url.host)) return null
        val handle = TrackedCallHandle(call)
        activeCalls.add(handle)
        return handle
    }

    fun unregister(handle: TrackedCallHandle?) {
        if (handle != null) activeCalls.remove(handle)
    }

    fun activeCount(): Int = activeCalls.size

    /**
     * 首次注册回调（`lastNetworkKey == null`）只记录基线网络，不中断正在运行的请求；
     * 仅当活跃默认网络发生实质变更时才取消陈旧连接。
     */
    fun onNetworkAvailable(networkKey: String): Int {
        val shouldAbort = synchronized(lock) {
            val previous = lastNetworkKey
            lastNetworkKey = networkKey
            previous != null && previous != networkKey
        }
        return if (shouldAbort) abortAllActive() else 0
    }

    fun onNetworkLost(networkKey: String): Int {
        val shouldAbort = synchronized(lock) {
            if (lastNetworkKey != networkKey) {
                false
            } else {
                lastNetworkKey = "$LOST_PREFIX$networkKey"
                true
            }
        }
        return if (shouldAbort) abortAllActive() else 0
    }

    fun abortAllActive(): Int {
        val snapshot = activeCalls.toList()
        var aborted = 0
        for (handle in snapshot) {
            handle.wasAbortedByNetworkSwitch = true
            if (runCatching { handle.call.cancel() }.isSuccess) {
                aborted++
            }
        }
        return aborted
    }

    companion object {
        private const val LOST_PREFIX = "__lost__:"
        private val LOOPBACK_HOSTS = setOf(
            "127.0.0.1",
            "localhost",
            "::1",
            "[::1]",
            "0.0.0.0",
        )
    }
}

class NetworkChangeAbortInterceptor(
    private val tracker: InFlightLlmCallTracker,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val handle = tracker.register(chain.call()) ?: return chain.proceed(chain.request())
        val response = try {
            chain.proceed(chain.request())
        } catch (t: Throwable) {
            tracker.unregister(handle)
            if (t is IOException && handle.wasAbortedByNetworkSwitch) {
                throw NetworkSwitchedIOException(cause = t)
            }
            throw t
        }
        val body = response.body
        if (body == null) {
            tracker.unregister(handle)
            return response
        }
        return response.newBuilder()
            .body(TrackedResponseBody(body, handle, tracker))
            .build()
    }

    private class TrackedResponseBody(
        private val delegate: ResponseBody,
        private val handle: InFlightLlmCallTracker.TrackedCallHandle,
        private val tracker: InFlightLlmCallTracker,
    ) : ResponseBody() {
        private val wrappedSource: BufferedSource by lazy {
            object : ForwardingSource(delegate.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    return try {
                        val n = super.read(sink, byteCount)
                        if (n == -1L) tracker.unregister(handle)
                        n
                    } catch (io: IOException) {
                        tracker.unregister(handle)
                        if (handle.wasAbortedByNetworkSwitch) {
                            throw NetworkSwitchedIOException(cause = io)
                        }
                        throw io
                    }
                }

                override fun close() {
                    try {
                        super.close()
                    } finally {
                        tracker.unregister(handle)
                    }
                }
            }.buffer()
        }

        override fun contentType(): MediaType? = delegate.contentType()
        override fun contentLength(): Long = delegate.contentLength()
        override fun source(): BufferedSource = wrappedSource
        override fun close() {
            try {
                delegate.close()
            } finally {
                tracker.unregister(handle)
            }
        }
    }
}

class AndroidNetworkChangeBridge(
    context: Context,
    private val tracker: InFlightLlmCallTracker,
) {
    private val appContext = context.applicationContext ?: context
    private val started = AtomicBoolean(false)
    private var registeredCallback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val aborted = tracker.onNetworkAvailable(networkKey(network))
                if (aborted > 0) {
                    Log.i(TAG, "默认网络切换至 ${networkKey(network)}，已主动中断 $aborted 个陈旧 LLM 连接")
                }
            }

            override fun onLost(network: Network) {
                val aborted = tracker.onNetworkLost(networkKey(network))
                if (aborted > 0) {
                    Log.i(TAG, "默认网络 ${networkKey(network)} 丢失，已主动中断 $aborted 个挂起 LLM 连接")
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            registeredCallback = callback
        }.onFailure { err ->
            started.set(false)
            Log.w(TAG, "注册默认网络切换监听失败", err)
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        val cb = registeredCallback ?: return
        registeredCallback = null
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun networkKey(network: Network): String =
        runCatching { network.networkHandle.toString() }.getOrElse { network.toString() }

    companion object {
        private const val TAG = "NetCallAborter"
    }
}
