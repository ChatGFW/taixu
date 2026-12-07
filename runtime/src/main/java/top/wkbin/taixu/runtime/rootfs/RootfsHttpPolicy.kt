package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.ResponseBody

internal const val PROOT_DISTRO_VERSION = "5.11.0"
internal const val PROOT_DISTRO_USER_AGENT = "TaiXu/proot-distro-$PROOT_DISTRO_VERSION"

/** 5.11.0 download policy: TLS redirects stay on TLS; bound inactivity, not total transfer time. */
internal fun OkHttpClient.forRootfsDownloads(): OkHttpClient = newBuilder()
    .readTimeout(2, TimeUnit.MINUTES)
    .writeTimeout(2, TimeUnit.MINUTES)
    .callTimeout(0, TimeUnit.MILLISECONDS)
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        val location = response.header("Location")
        if (response.code in setOf(301, 302, 303, 307, 308) && location != null &&
            response.request.url.isHttps && response.request.url.resolve(location)?.isHttps == false
        ) {
            response.close()
            throw IOException("RootFS 下载禁止从 HTTPS 重定向到 HTTP")
        }
        response
    }
    .build()

/**
 * 读取 Registry / 镜像源文本或 JSON 元数据并做截断检测：
 * 实际字节数少于 Content-Length 声明值时抛出 [IOException] 以便重试并快速失败。
 */
internal fun readMetadataBody(body: ResponseBody?, url: String): ByteArray {
    val declared = body?.contentLength() ?: -1L
    val raw = body?.bytes() ?: ByteArray(0)
    if (declared > 0L && raw.size.toLong() < declared) {
        throw IOException(
            "Registry 元数据响应被截断（$url）：Content-Length 声明 $declared 字节，实际收到 ${raw.size} 字节",
        )
    }
    return raw
}

/**
 * 以原子替换方式将 [source] 发布到 [target]，覆盖已存在的目标文件而不预先 unlink，
 * 对齐 proot-distro 5.11.0 (e469bad) 非破坏性缓存替换语义。
 */
internal fun atomicReplaceFile(source: File, target: File) {
    target.parentFile?.mkdirs()
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (_: IOException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
