package top.wkbin.taixu.harness.export

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage

@Serializable
data class ChatReplayEntry(
    val role: String,
    val createdAt: Long,
    val text: String,
    val tool: String? = null,
    val success: Boolean? = null,
)

@Serializable
data class ChatReplayDocument(
    val format: String = "taixu-replay-v1",
    val exportedAt: Long,
    val entries: List<ChatReplayEntry>,
)

data class EncryptedReplayPackage(
    val envelopeBytes: ByteArray,
    val keyBase64Url: String,
    val envelopeBase64: String,
    val itemCount: Int,
)

/**
 * 零明文泄露对话回放编码器（借鉴 TXR1 / AES-256-GCM 密文与密钥分离架构）。
 *
 * 1. 先经 [SensitiveDataRedactor] 对用户输入、助手回复、工具入参与工具输出全量脱敏；
 * 2. GZIP 压缩后以随机 256-bit 密钥 + 12 字节 IV 执行 AES-GCM 加密，生成 `"TXR1" || IV || CIPHERTEXT`；
 * 3. 可打包为无外部依赖的自解密离线 HTML：页面仅含密文，密钥通过 `#k=<base64url>` 片段传入，服务端/中转通道不接触明文或密钥。
 */
object ChatReplayArchive {
    private val MAGIC = byteArrayOf('T'.code.toByte(), 'X'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte())
    private const val IV_BYTES = 12
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BITS = 128
    private const val MAX_DECOMPRESSED_BYTES = 64 * 1024 * 1024
    private const val TOOL_TEXT_LIMIT = 600

    private val random = SecureRandom()
    private val json = Json { prettyPrint = false; encodeDefaults = true }

    fun buildDocument(
        messages: List<HarnessMessage>,
        exportedAt: Long,
        redactor: SensitiveDataRedactor? = null,
    ): ChatReplayDocument {
        fun clean(raw: String): String = redactor?.redact(raw) ?: raw
        val entries = messages.mapNotNull { msg ->
            when (msg) {
                is UserMessage -> ChatReplayEntry("user", msg.createdAt, clean(msg.text.trim()))
                is AssistantText -> ChatReplayEntry("assistant", msg.createdAt, clean(msg.textContent.toString().trim()))
                is ToolCall -> ChatReplayEntry(
                    role = "tool_call",
                    createdAt = msg.createdAt,
                    text = clean(msg.args.toString().take(TOOL_TEXT_LIMIT).trim()),
                    tool = msg.tool.name.lowercase(Locale.ROOT),
                )
                is ToolResult -> ChatReplayEntry(
                    role = "tool_result",
                    createdAt = msg.createdAt,
                    text = clean(msg.output.take(TOOL_TEXT_LIMIT).trim()),
                    success = msg.success,
                )
                else -> null
            }
        }
        return ChatReplayDocument(exportedAt = exportedAt, entries = entries)
    }

    fun encrypt(
        messages: List<HarnessMessage>,
        exportedAt: Long,
        redactor: SensitiveDataRedactor? = null,
    ): EncryptedReplayPackage {
        val doc = buildDocument(messages, exportedAt, redactor)
        val rawJson = json.encodeToString(ChatReplayDocument.serializer(), doc).toByteArray(Charsets.UTF_8)
        val pkg = encryptEnvelope(rawJson)
        return pkg.copy(itemCount = doc.entries.size)
    }

    fun encryptEnvelope(plaintextUtf8: ByteArray): EncryptedReplayPackage {
        val compressed = ByteArrayOutputStream().use { baos ->
            GZIPOutputStream(baos).use { gz -> gz.write(plaintextUtf8) }
            baos.toByteArray()
        }
        val keyBytes = ByteArray(KEY_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(compressed)

        val envelope = ByteArray(MAGIC.size + IV_BYTES + encrypted.size)
        System.arraycopy(MAGIC, 0, envelope, 0, MAGIC.size)
        System.arraycopy(iv, 0, envelope, MAGIC.size, IV_BYTES)
        System.arraycopy(encrypted, 0, envelope, MAGIC.size + IV_BYTES, encrypted.size)

        val keyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes)
        val envB64 = Base64.getEncoder().encodeToString(envelope)
        return EncryptedReplayPackage(envelope, keyB64, envB64, itemCount = 0)
    }

    fun decryptEnvelope(envelopeBytes: ByteArray, keyBase64Url: String): ByteArray {
        require(envelopeBytes.size > MAGIC.size + IV_BYTES + 16) { "密文信封长度无效" }
        for (i in MAGIC.indices) {
            require(envelopeBytes[i] == MAGIC[i]) { "不支持的密文信封格式（非 TXR1）" }
        }
        val keyBytes = Base64.getUrlDecoder().decode(keyBase64Url.trim())
        require(keyBytes.size == KEY_BYTES) { "解密密钥长度无效" }
        val iv = envelopeBytes.copyOfRange(MAGIC.size, MAGIC.size + IV_BYTES)
        val ciphertext = envelopeBytes.copyOfRange(MAGIC.size + IV_BYTES, envelopeBytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val compressed = cipher.doFinal(ciphertext)

        return GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = gz.read(buf)
                if (n < 0) break
                total += n
                require(total <= MAX_DECOMPRESSED_BYTES) { "回放数据解压超出 64MB 安全上限" }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    fun buildOfflineReplayHtml(pkg: EncryptedReplayPackage, exportedAt: Long): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(exportedAt))
        return """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>太墟加密会话回放 · $stamp</title>
<style>
:root{color-scheme:light dark;--bg:#f6f7fb;--card:#fff;--fg:#1a1d26;--muted:#64748b;--accent:#2563eb;--border:#e2e8f0}
@media(prefers-color-scheme:dark){:root{--bg:#0f172a;--card:#1e293b;--fg:#f1f5f9;--muted:#94a3b8;--accent:#60a5fa;--border:#334155}}
body{margin:0;padding:20px;font-family:system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);line-height:1.55}
.wrap{max-width:780px;margin:0 auto}.box{background:var(--card);border:1px solid var(--border);border-radius:12px;padding:16px;margin-bottom:14px}
input{width:100%;box-sizing:border-box;padding:10px;border:1px solid var(--border);border-radius:8px;background:var(--bg);color:var(--fg);font-family:monospace}
button{margin-top:10px;padding:9px 16px;border:0;border-radius:8px;background:var(--accent);color:#fff;font-weight:600;cursor:pointer}
.role{font-size:12px;font-weight:700;color:var(--accent);margin-bottom:6px;text-transform:uppercase}
pre{white-space:pre-wrap;word-break:break-word;margin:0;font-family:inherit}
</style>
</head>
<body>
<div class="wrap">
  <div class="box">
    <h2 style="margin:0 0 6px">太墟零泄露加密回放（TXR1）</h2>
    <div style="font-size:13px;color:var(--muted)">导出时间：$stamp · 共 ${pkg.itemCount} 条脱敏事件 · 纯浏览器本地 AES-256-GCM 解密</div>
    <div id="unlock" style="margin-top:12px">
      <input id="keyInput" placeholder="粘贴解密口令（#k=... 或 43 位密钥）">
      <button onclick="unlockReplay()">解密回放</button>
      <div id="err" style="color:#ef4444;font-size:13px;margin-top:8px"></div>
    </div>
  </div>
  <div id="timeline"></div>
</div>
<script>
const PAYLOAD_B64 = "${pkg.envelopeBase64}";
function b64uToBytes(s){const clean=s.trim().replace(/^#?k=/,'').replace(/-/g,'+').replace(/_/g,'/');const pad=clean+'='.repeat((4-clean.length%4)%4);return Uint8Array.from(atob(pad),c=>c.charCodeAt(0));}
async function unlockReplay(raw){
  const err=document.getElementById('err');err.textContent='';
  try{
    const k=b64uToBytes(raw||document.getElementById('keyInput').value);
    const env=Uint8Array.from(atob(PAYLOAD_B64),c=>c.charCodeAt(0));
    if(env[0]!==84||env[1]!==88||env[2]!==82||env[3]!==49)throw new Error('信封头无效');
    const key=await crypto.subtle.importKey('raw',k,{name:'AES-GCM'},false,['decrypt']);
    const gz=await crypto.subtle.decrypt({name:'AES-GCM',iv:env.slice(4,16)},key,env.slice(16));
    const ds=new Response(new Blob([gz]).stream().pipeThrough(new DecompressionStream('gzip')));
    const doc=JSON.parse(await ds.text());
    document.getElementById('unlock').style.display='none';
    const root=document.getElementById('timeline');
    root.innerHTML='';
    for(const e of doc.entries){
      const d=document.createElement('div');d.className='box';
      const r=document.createElement('div');r.className='role';
      r.textContent=(e.tool?e.role+' · '+e.tool:e.role)+(e.success===true?' ✓':e.success===false?' ✗':'');
      const p=document.createElement('pre');p.textContent=e.text;
      d.appendChild(r);d.appendChild(p);root.appendChild(d);
    }
  }catch(ex){err.textContent='解密失败：请核对密钥或检查浏览器 WebCrypto 支持';}
}
if(location.hash.includes('k=')){document.getElementById('keyInput').value=location.hash;unlockReplay(location.hash);}
</script>
</body>
</html>"""
    }
}
