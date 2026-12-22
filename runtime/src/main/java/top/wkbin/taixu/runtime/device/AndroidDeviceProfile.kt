package top.wkbin.taixu.runtime.device

import android.os.Build
import top.wkbin.taixu.core.common.device.DeviceProfile

/**
 * Android 宿主设备档案读取器：通过反射只读 `android.os.SystemProperties.get`，
 * 避免派生外部 `getprop` 进程，并在进程内懒加载缓存。
 */
object AndroidDeviceProfile {
    val current: DeviceProfile by lazy {
        DeviceProfile.resolve(
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
            product = Build.PRODUCT,
            display = Build.DISPLAY.orEmpty(),
            incremental = Build.VERSION.INCREMENTAL.orEmpty(),
            property = ::readSystemProperty,
        )
    }

    /** 只读系统属性，读取失败或为空时返回 null。 */
    fun readSystemProperty(name: String): String? = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val method = clazz.getMethod("get", String::class.java)
        (method.invoke(null, name) as? String)?.trim()?.takeIf(String::isNotEmpty)
    }.getOrNull()

    /** 读取系统 `service.adb.tls.port`（Android 无线调试当前连接端口，可能受 ROM 限制不可读）。 */
    fun readWirelessAdbTlsPort(): Int? =
        readSystemProperty("service.adb.tls.port")?.toIntOrNull()?.takeIf { it in 1024..65535 }
}
