package com.ai.assistance.showerclient

import android.content.Context
import android.os.DeadObjectException
import android.os.RemoteException
import android.view.Surface
import com.ai.assistance.shower.IShowerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Binder 客户端：建屏 / 输入 / 截图，以及 [setDisplaySurface] 直挂预览。 */
class ShowerController {

    companion object {
        private const val TAG = "ShowerController"
        private const val CODEC_SIZE_ALIGNMENT = 16
        @Volatile
        private var binderService: IShowerService? = null
        private fun alignToCodecBlockSize(value: Int): Int =
            ((value + CODEC_SIZE_ALIGNMENT - 1) / CODEC_SIZE_ALIGNMENT) * CODEC_SIZE_ALIGNMENT
        private suspend fun getBinder(context: Context? = null): IShowerService? = withContext(Dispatchers.IO) {
            if (binderService?.asBinder()?.isBinderAlive == true) {
                return@withContext binderService
            }
            fun clearDeadService() {
                binderService = null
                ShowerBinderRegistry.setService(null)
            }
            val maxAttempts = if (context != null) 2 else 1
            var attempt = 0
            while (attempt < maxAttempts) {
                attempt++
                try {
                    val cachedService = ShowerBinderRegistry.getService()
                    val binder = cachedService?.asBinder()
                    val alive = binder?.isBinderAlive == true
                    ShowerLog.d(TAG, "getBinder: attempt=$attempt cachedService=$cachedService binder=$binder alive=$alive")
                    if (cachedService != null && alive) {
                        binderService = cachedService
                        ShowerLog.d(TAG, "Connected to Shower Binder service on attempt=$attempt")
                        return@withContext binderService
                    } else {
                        ShowerLog.w(TAG, "No alive Shower Binder cached in ShowerBinderRegistry on attempt=$attempt")
                        clearDeadService()
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ShowerLog.e(TAG, "Failed to connect to Binder service on attempt=$attempt", e)
                    clearDeadService()
                }
                if (context != null && attempt == 1) {
                    try {
                        val ctx = context.applicationContext
                        ShowerLog.d(TAG, "getBinder: attempting to restart Shower server after connection failure")
                        val ok = ShowerServerManager.ensureServerStarted(ctx)
                        if (!ok) {
                            ShowerLog.e(TAG, "getBinder: failed to restart Shower server")
                            break
                        }
                        // Wait a bit for broadcast to propagate
                        delay(200)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        ShowerLog.e(TAG, "getBinder: exception while restarting Shower server", e)
                        break
                    }
                }
            }
            null
        }
    }

    @Volatile
    private var virtualDisplayId: Int? = null

    fun getDisplayId(): Int? = virtualDisplayId

    @Volatile
    private var videoWidth: Int = 0

    @Volatile
    private var videoHeight: Int = 0

    @Volatile
    private var lastEnsureFailure: String? = null

    fun getLastEnsureFailure(): String? = lastEnsureFailure

    fun getVideoSize(): Pair<Int, Int>? =
        if (videoWidth > 0 && videoHeight > 0) Pair(videoWidth, videoHeight) else null

    private fun clearCachedBinder() {
        binderService = null
        ShowerBinderRegistry.setService(null)
    }

    private fun resetLocalDisplayState() {
        virtualDisplayId = null
        videoWidth = 0
        videoHeight = 0
    }

    private fun isBinderDied(e: Throwable): Boolean =
        e is DeadObjectException || e is RemoteException || e.cause is DeadObjectException

    private val frames = ShowerFrameBuffer()

    fun setBinaryHandler(handler: ((ByteArray) -> Unit)?) {
        frames.setHandler(handler, TAG, virtualDisplayId)
    }

    suspend fun requestScreenshot(timeoutMs: Long = 5000L): ByteArray? =
        withContext(Dispatchers.IO) {
            val service = getBinder() ?: return@withContext null
            val id = virtualDisplayId ?: return@withContext null
            try {
                withTimeout(timeoutMs) {
                    service.requestScreenshot(id)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ShowerLog.e(TAG, "requestScreenshot failed for $id", e)
                null
            }
        }

    /**
     * Prepares this controller to inject input on the physical main display (displayId=0)
     * without creating a virtual display.
     */
    suspend fun prepareMainDisplay(context: Context): Boolean = withContext(Dispatchers.IO) {
        fun doPrepare(service: IShowerService): Boolean {
            // If this controller was previously bound to a virtual display, release it first.
            val oldId = virtualDisplayId
            if (oldId != null && oldId > 0) {
                runCatching { service.setVideoSink(oldId, null) }
                runCatching { service.destroyDisplay(oldId) }
            }
            virtualDisplayId = 0
            videoWidth = 0
            videoHeight = 0
            // Probe the input path once. keyCode=0 (KEYCODE_UNKNOWN) should be harmless.
            service.injectKey(0, 0)
            ShowerLog.d(TAG, "prepareMainDisplay complete, displayId=0")
            return true
        }
        val service = getBinder(context) ?: return@withContext false
        try {
            doPrepare(service)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ShowerLog.e(TAG, "prepareMainDisplay failed", e)
            resetLocalDisplayState()
            if (!isBinderDied(e)) {
                return@withContext false
            }
            clearCachedBinder()
            try {
                ShowerLog.d(TAG, "prepareMainDisplay: binder died, restarting Shower server and retrying")
                val ok = ShowerServerManager.ensureServerStarted(context.applicationContext)
                if (!ok) {
                    ShowerLog.e(TAG, "prepareMainDisplay: failed to restart Shower server")
                    return@withContext false
                }
                delay(200)
                val retryService = getBinder(context) ?: return@withContext false
                doPrepare(retryService)
            } catch (retryError: Exception) {
                if (retryError is CancellationException) throw retryError
                ShowerLog.e(TAG, "prepareMainDisplay retry failed", retryError)
                resetLocalDisplayState()
                clearCachedBinder()
                false
            }
        }
    }

    suspend fun ensureDisplay(
        context: Context,
        width: Int,
        height: Int,
        dpi: Int,
        bitrateKbps: Int? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        lastEnsureFailure = null
        val targetWidth = alignToCodecBlockSize(width)
        val targetHeight = alignToCodecBlockSize(height)
        val bitrate = bitrateKbps ?: 0
        suspend fun doEnsure(service: IShowerService): Boolean {
            val existingId = virtualDisplayId
            if (existingId != null && videoWidth == targetWidth && videoHeight == targetHeight) {
                ShowerLog.d(TAG, "ensureDisplay reuse existing displayId=$existingId, size=${videoWidth}x${videoHeight}")
                return true
            }
            // displayId 0=主屏（prepareMainDisplay）为全会话共享，绝不销毁（守卫同 shutdown/doPrepare 的 id>0）
            if (existingId != null && existingId > 0) {
                try {
                    service.destroyDisplay(existingId)
                    ShowerLog.d(TAG, "ensureDisplay: destroyed previous displayId=$existingId before recreate")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ShowerLog.w(TAG, "ensureDisplay: failed to destroy previous displayId=$existingId before recreate", e)
                }
            }
            resetLocalDisplayState()
            val id = service.ensureDisplay(targetWidth, targetHeight, dpi, bitrate)
            if (id < 0) {
                resetLocalDisplayState()
                val serverLog = runCatching { ShowerServerManager.readRecentServerLog() }.getOrNull()
                val summary = serverLog?.lineSequence()
                    ?.map { it.trim() }
                    ?.lastOrNull { it.contains("ensureDisplay failed") || it.contains("rejected") || it.contains("Exception") }
                lastEnsureFailure = summary ?: "服务端返回无效 displayId=$id"
                val detail = if (!serverLog.isNullOrBlank()) "\n--- shower.log ---\n$serverLog" else ""
                ShowerLog.e(TAG, "ensureDisplay: server reported invalid displayId=$id$detail")
                return false
            }
            virtualDisplayId = id
            videoWidth = targetWidth
            videoHeight = targetHeight
            ShowerLog.d(TAG, "ensureDisplay complete, new displayId=$virtualDisplayId, size=${videoWidth}x${videoHeight}")
            return true
        }

        val service = getBinder(context) ?: return@withContext false
        try {
            doEnsure(service)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ShowerLog.e(TAG, "ensureDisplay failed", e)
            resetLocalDisplayState()
            if (!isBinderDied(e)) {
                return@withContext false
            }

            clearCachedBinder()
            try {
                ShowerLog.d(TAG, "ensureDisplay: binder died, restarting Shower server and retrying")
                val ok = ShowerServerManager.ensureServerStarted(context.applicationContext)
                if (!ok) {
                    ShowerLog.e(TAG, "ensureDisplay: failed to restart Shower server")
                    return@withContext false
                }
                delay(200)
                val retryService = getBinder(context) ?: return@withContext false
                doEnsure(retryService)
            } catch (retryError: Exception) {
                if (retryError is CancellationException) throw retryError
                ShowerLog.e(TAG, "ensureDisplay retry failed", retryError)
                resetLocalDisplayState()
                clearCachedBinder()
                false
            }
        }
    }

    private suspend inline fun withDisplay(
        opLabel: String,
        crossinline block: (IShowerService, Int) -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val service = getBinder() ?: return@withContext false
        val id = virtualDisplayId ?: return@withContext false
        try {
            block(service, id)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ShowerLog.e(TAG, "$opLabel failed on $id", e)
            false
        }
    }

    suspend fun launchApp(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return withDisplay("launchApp($packageName)") { service, id ->
            service.launchApp(packageName, id)
            true
        }
    }

    suspend fun tap(x: Int, y: Int): Boolean =
        withDisplay("tap($x, $y)") { service, id ->
            service.tap(id, x.toFloat(), y.toFloat())
            true
        }

    suspend fun swipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long = 300L,
    ): Boolean = withDisplay("swipe") { service, id ->
        service.swipe(id, startX.toFloat(), startY.toFloat(), endX.toFloat(), endY.toFloat(), durationMs)
        true
    }

    suspend fun touchDown(x: Int, y: Int): Boolean =
        withDisplay("touchDown($x, $y)") { service, id ->
            service.touchDown(id, x.toFloat(), y.toFloat())
            true
        }

    suspend fun touchMove(x: Int, y: Int): Boolean =
        withDisplay("touchMove($x, $y)") { service, id ->
            service.touchMove(id, x.toFloat(), y.toFloat())
            true
        }

    suspend fun touchUp(x: Int, y: Int): Boolean =
        withDisplay("touchUp($x, $y)") { service, id ->
            service.touchUp(id, x.toFloat(), y.toFloat())
            true
        }

    /** 直挂客户端 Surface（null=回到保活占位面）。 */
    suspend fun setDisplaySurface(surface: Surface?): Boolean =
        withDisplay("setDisplaySurface") { service, id ->
            service.setDisplaySurface(id, surface)
            ShowerLog.d(TAG, "setDisplaySurface display=$id attached=${surface != null}")
            true
        }

    /** UiAutomation ACTION_SET_TEXT；失败时由上层回退剪贴板粘贴。 */
    suspend fun setText(text: String, replace: Boolean = false): Boolean =
        withDisplay("setText") { service, id ->
            service.setText(id, text, replace)
        }

    /** 原样注入 MotionEvent（多指）；坐标须已映射到 VD。 */
    suspend fun injectMotionEvent(event: android.view.MotionEvent): Boolean =
        withDisplay("injectMotionEvent") { service, id ->
            service.injectMotionEvent(id, event)
            true
        }

    suspend fun injectTouchEvent(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long,
        pressure: Float,
        size: Float,
        metaState: Int,
        xPrecision: Float,
        yPrecision: Float,
        deviceId: Int,
        edgeFlags: Int,
    ): Boolean = withDisplay("injectTouchEvent(action=$action, x=$x, y=$y)") { service, id ->
        service.injectTouchEvent(
            id, action, x, y, downTime, eventTime,
            pressure, size, metaState, xPrecision, yPrecision, deviceId, edgeFlags,
        )
        true
    }

    fun shutdown() {
        ShowerLog.d(TAG, "shutdown requested for display $virtualDisplayId")
        val service = binderService
        val id = virtualDisplayId
        virtualDisplayId = null
        videoWidth = 0
        videoHeight = 0
        frames.clear()
        if (id != null && id > 0 && service?.asBinder()?.isBinderAlive == true) {
            try {
                runCatching { service.setVideoSink(id, null) }
                service.destroyDisplay(id)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ShowerLog.e(TAG, "shutdown: destroyDisplay failed for $id", e)
            }
        }
    }

    suspend fun key(keyCode: Int): Boolean = keyWithMeta(keyCode, 0)

    suspend fun keyWithMeta(keyCode: Int, metaState: Int): Boolean =
        withDisplay("keyWithMeta(keyCode=$keyCode, metaState=$metaState)") { service, id ->
            if (metaState == 0) {
                service.injectKey(id, keyCode)
            } else {
                service.injectKeyWithMeta(id, keyCode, metaState)
            }
            true
        }
}
