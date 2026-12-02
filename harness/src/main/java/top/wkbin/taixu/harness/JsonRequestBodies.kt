package top.wkbin.taixu.harness

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToStream
import okhttp3.MediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer

/**
 * 将 [JsonObject] 直接流式 UTF-8 编码进 Okio 分段缓冲并转为 [RequestBody]，
 * 真正省去 `JsonObject.toString()` 产生的整份多 MB UTF-16 中间字符串峰值。
 */
@OptIn(ExperimentalSerializationApi::class)
internal fun JsonObject.toJsonRequestBody(mediaType: MediaType): RequestBody {
    val buffer = Buffer()
    Json.encodeToStream(JsonObject.serializer(), this, buffer.outputStream())
    return buffer.readByteString().toRequestBody(mediaType)
}
