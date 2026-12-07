package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/** Cache manifests by verified content digest, allowing a pinned pull to run entirely offline. */
internal class OciManifestStore(
    private val retryPolicy: OciHttpRetryPolicy = OciHttpRetryPolicy(),
) {
    data class Manifest(val body: JsonObject, val digest: String)

    fun get(
        url: String,
        authorization: () -> String,
        accept: String,
        client: OkHttpClient,
        expectedDigest: String? = null,
        cacheDir: File? = null,
        imageRef: String = url,
        endpointHost: String = "",
        hasCredentials: Boolean = false,
    ): Manifest {
        val cached = expectedDigest?.let { cacheFile(cacheDir, it) }
        if (cached?.isFile == true) {
            val raw = runCatching { cached.readBytes() }.getOrNull()
            if (raw != null && digest(raw) == expectedDigest) {
                val body = parse(raw)
                validateManifestMediaType(body)
                return Manifest(body, expectedDigest)
            }
            // 对齐 proot-distro 5.11.0 (e469bad)：不按名称 unlink 损坏缓存，由后续原子 rename 覆盖。
        }
        val authHeader = formatAuthorizationHeader(authorization())
        return retryPolicy.executeBlocking(
            requestFactory = {
                Request.Builder().url(url).header("Accept", accept)
                    .header("User-Agent", PROOT_DISTRO_USER_AGENT)
                    .apply { authHeader?.let { header("Authorization", it) } }
                    .build()
            },
            client = client,
            imageRef = imageRef,
            endpointHost = endpointHost,
            hasCredentials = hasCredentials,
        ) { response ->
            val raw = readMetadataBody(response.body, url)
            val actual = digest(raw)
            check(expectedDigest == null || actual == expectedDigest) { "OCI manifest 与固定 digest 不匹配" }
            val headerDigest = response.header("Docker-Content-Digest")
            if (headerDigest != null) {
                check(isValidSha256Digest(headerDigest) && headerDigest == actual) {
                    "OCI manifest 与响应摘要不匹配"
                }
            }
            val body = parse(raw)
            validateManifestMediaType(body)
            val result = Manifest(body, actual)
            cacheFile(cacheDir, actual)?.let { target ->
                if (target.isFile && runCatching { digest(target.readBytes()) }.getOrNull() == actual) return@let
                target.parentFile?.mkdirs()
                val partial = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.part")
                try {
                    partial.writeBytes(raw)
                    atomicReplaceFile(partial, target)
                } finally {
                    if (partial.exists()) partial.delete()
                }
            }
            result
        }
    }

    private fun validateManifestMediaType(body: JsonObject) {
        if ("mediaType" !in body) return
        val element = body["mediaType"]
        val mediaType = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: error("OCI manifest mediaType 无效")
        check('\n' !in mediaType && '\r' !in mediaType && mediaType in ALLOWED_MANIFEST_MEDIA_TYPES) {
            "OCI manifest mediaType 无效"
        }
    }

    private fun formatAuthorizationHeader(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("Bearer ", ignoreCase = true) ||
            trimmed.startsWith("Basic ", ignoreCase = true)
        ) {
            trimmed
        } else {
            "Bearer $trimmed"
        }
    }

    private fun cacheFile(dir: File?, value: String): File? {
        require(isValidSha256Digest(value)) { "非法或不支持的 OCI manifest digest" }
        return dir?.let { File(it, "sha256-${value.substringAfter(':')}.manifest.json") }
    }

    private fun isValidSha256Digest(value: String): Boolean =
        '\n' !in value && '\r' !in value && SHA256_DIGEST_RE.matches(value)

    private fun parse(raw: ByteArray): JsonObject = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
    private fun digest(raw: ByteArray): String = "sha256:" + MessageDigest.getInstance("SHA-256")
        .digest(raw).joinToString("") { "%02x".format(it) }

    private companion object {
        val SHA256_DIGEST_RE = Regex("sha256:[a-f0-9]{64}")
        val ALLOWED_MANIFEST_MEDIA_TYPES = setOf(
            "application/vnd.oci.image.manifest.v1+json",
            "application/vnd.docker.distribution.manifest.v2+json",
            "application/vnd.oci.image.index.v1+json",
            "application/vnd.docker.distribution.manifest.list.v2+json",
        )
    }
}
