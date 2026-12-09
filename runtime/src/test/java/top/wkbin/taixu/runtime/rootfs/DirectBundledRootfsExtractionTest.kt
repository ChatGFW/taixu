package top.wkbin.taixu.runtime.rootfs

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.SeekableInputStream
import org.tukaani.xz.XZOutputStream
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.runtime.DistributionCatalog
import top.wkbin.taixu.runtime.DownloadProgress
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RegistryRoute
import top.wkbin.taixu.runtime.RuntimePathManager

class DirectBundledRootfsExtractionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var baseDir: File
    private lateinit var pathManager: RuntimePathManager
    private lateinit var installer: RootfsInstaller
    private lateinit var logger: AppLogger

    @Before
    fun setUp() {
        baseDir = tempFolder.newFolder("runtime-base")
        val context = TestContext(baseDir)
        logger = AppLogger(context, SensitiveDataRedactor { it })
        val validator = RootfsValidator(ElfInspector())
        pathManager = RuntimePathManager(context, validator)
        pathManager.ensureDirectories()
        val okHttp = OkHttpClient()
        installer = RootfsInstaller(
            pathManager = pathManager,
            tarStreamExtractor = TarStreamExtractor(logger),
            rootfsValidator = validator,
            logger = logger,
            ociRegistryClient = OciRegistryClient(okHttp, logger),
            lxcImagesClient = LxcImagesClient(okHttp, logger),
        )
    }

    @Test
    fun `direct seekable multi-block xz extraction succeeds without cache copy`() = runBlocking {
        val archiveBytes = buildMultiBlockRootfsTarXz()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(archiveBytes).joinToString("") { "%02x".format(it) }
        var seekableOpened = 0
        val source = object : BundledRootfsSource {
            override suspend fun materialize(distroId: String, targetDir: File): BundledRootfs? = null
            override suspend fun openDirect(distroId: String): DirectBundledRootfs = DirectBundledRootfs(
                archiveName = "rootfs-arm64.tar.xz",
                expectedBytes = archiveBytes.size.toLong(),
                version = "24.04-bundled",
                assetId = "asset-multi",
                sha256 = sha256,
                openSequential = { ByteArrayInputStream(archiveBytes) },
                openSeekable = {
                    seekableOpened++
                    ByteArraySeekableInputStream(archiveBytes)
                },
            )
        }
        val stages = mutableListOf<String>()
        val cacheDir = tempFolder.newFolder("cache")
        val provisioner = BundledRootfsProvisioner(installer, source, cacheDir, logger)
        val result = provisioner.install(
            distribution = DistributionCatalog.require("ubuntu"),
            route = RegistryRoute.AUTO,
            onStage = { stages += it },
            onProgress = { _: DownloadProgress -> },
        )

        assertTrue("Expected Success but got ${result.errorOrNull()?.message}", result is AppResult.Success)
        assertTrue("Parallel seekable XZ path should open 2 decoders", seekableOpened >= 2)
        assertTrue(stages.any { it.contains("并发解压") })
        assertTrue(File(pathManager.rootfsDir("ubuntu"), "etc/os-release").isFile)
        assertTrue(File(pathManager.rootfsDir("ubuntu"), "bin/sh").isFile)
        assertFalse(File(cacheDir, "bundled-rootfs").exists())
    }

    @Test
    fun `direct sequential fallback succeeds when openSeekable is null and rejects bad checksum`() = runBlocking {
        val archiveBytes = buildMultiBlockRootfsTarXz()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(archiveBytes).joinToString("") { "%02x".format(it) }
        val stages = mutableListOf<String>()
        val sourceSequentialOnly = object : BundledRootfsSource {
            override suspend fun materialize(distroId: String, targetDir: File): BundledRootfs? = null
            override suspend fun openDirect(distroId: String): DirectBundledRootfs = DirectBundledRootfs(
                archiveName = "rootfs-arm64.tar.xz",
                expectedBytes = archiveBytes.size.toLong(),
                version = "24.04-seq",
                assetId = "asset-seq",
                sha256 = sha256,
                openSequential = { ByteArrayInputStream(archiveBytes) },
                openSeekable = null,
            )
        }
        val cacheDir = tempFolder.newFolder("cache_seq")
        val okRes = BundledRootfsProvisioner(installer, sourceSequentialOnly, cacheDir, logger).install(
            distribution = DistributionCatalog.require("ubuntu"),
            route = RegistryRoute.AUTO,
            onStage = { stages += it },
            onProgress = {},
        )
        assertTrue(okRes is AppResult.Success)
        assertTrue(stages.any { it.contains("流式解压") })

        // SHA-256 校验失败不得尝试解包
        val badSha = RootfsArchiveStreams.verifyStreamSha256(
            openStream = { ByteArrayInputStream(archiveBytes) },
            expectedBytes = archiveBytes.size.toLong(),
            expectedSha256 = "0".repeat(64),
        )
        assertFalse(badSha)
        assertEquals(0, stages.count { it.contains("OCI") })
    }

    private fun buildMultiBlockRootfsTarXz(): ByteArray {
        val interp = "/lib/ld-linux-aarch64.so.1"
        val shElf = createMinimalAarch64Elf(interp)
        val ldElf = createMinimalAarch64Elf(null)

        val tarBytes = ByteArrayOutputStream().also { out ->
            fun putEntry(name: String, data: ByteArray, mode: Int) {
                val header = ByteArray(512)
                fun writeAscii(offset: Int, value: String) {
                    value.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
                }
                fun writeOctal(offset: Int, width: Int, value: Long) {
                    val str = value.toString(8).padStart(width - 1, '0')
                    str.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
                    header[offset + width - 1] = 0
                }
                writeAscii(0, name)
                writeOctal(100, 8, mode.toLong())
                writeOctal(108, 8, 0L)
                writeOctal(116, 8, 0L)
                writeOctal(124, 12, data.size.toLong())
                writeOctal(136, 12, 1_700_000_000L)
                for (i in 148 until 156) header[i] = ' '.code.toByte()
                header[156] = '0'.code.toByte()
                writeAscii(257, "ustar\u0000")
                writeAscii(263, "00")
                val csum = header.sumOf { it.toInt() and 0xff }.toLong()
                val oct = csum.toString(8).padStart(6, '0')
                oct.toByteArray(Charsets.US_ASCII).copyInto(header, 148)
                header[154] = 0
                header[155] = ' '.code.toByte()
                out.write(header)
                out.write(data)
                val rem = data.size % 512
                if (rem != 0) out.write(ByteArray(512 - rem))
            }
            putEntry("etc/os-release", "ID=ubuntu\nVERSION_ID=\"24.04\"\n".toByteArray(), 0b110_100_100)
            putEntry("bin/sh", shElf, 0b111_101_101)
            putEntry("lib/ld-linux-aarch64.so.1", ldElf, 0b111_101_101)
            putEntry("usr/share/filler.bin", ByteArray(64 * 1024) { (it and 0xff).toByte() }, 0b110_100_100)
            out.write(ByteArray(1024))
        }.toByteArray()

        val split = tarBytes.size / 2
        return ByteArrayOutputStream().also { raw ->
            XZOutputStream(raw, LZMA2Options(1)).use { xz ->
                xz.write(tarBytes, 0, split)
                xz.endBlock()
                xz.write(tarBytes, split, tarBytes.size - split)
                xz.finish()
            }
        }.toByteArray()
    }

    private fun createMinimalAarch64Elf(interpreter: String?): ByteArray {
        val hasInterp = interpreter != null
        val interpBytes = interpreter?.let { (it + "\u0000").toByteArray(Charsets.UTF_8) } ?: ByteArray(0)
        val total = 64 + (if (hasInterp) 56 + interpBytes.size else 0)
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x7f).put('E'.code.toByte()).put('L'.code.toByte()).put('F'.code.toByte())
        buf.put(2).put(1).put(1) // 64-bit, LSB, version
        buf.position(16)
        buf.putShort(2) // ET_EXEC
        buf.putShort(ElfInspector.EM_AARCH64.toShort())
        buf.putInt(1)
        buf.position(32)
        buf.putLong(if (hasInterp) 64L else 0L) // e_phoff
        buf.position(52)
        buf.putShort(64) // e_ehsize
        buf.putShort(56) // e_phentsize
        buf.putShort(if (hasInterp) 1 else 0) // e_phnum
        if (hasInterp) {
            buf.position(64)
            buf.putInt(3) // PT_INTERP
            buf.putInt(4)
            buf.putLong(120L) // p_offset = 64 + 56
            buf.putLong(0L)
            buf.putLong(0L)
            buf.putLong(interpBytes.size.toLong()) // p_filesz
            buf.putLong(interpBytes.size.toLong())
            buf.putLong(1L)
            buf.position(120)
            buf.put(interpBytes)
        }
        return buf.array()
    }

    private class ByteArraySeekableInputStream(private val data: ByteArray) : SeekableInputStream() {
        private var pos = 0
        override fun length(): Long = data.size.toLong()
        override fun position(): Long = pos.toLong()
        override fun seek(p: Long) {
            if (p < 0L) throw IOException("Negative seek: $p")
            pos = p.toInt().coerceAtMost(data.size)
        }
        override fun read(): Int = if (pos >= data.size) -1 else data[pos++].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= data.size) return -1
            val count = minOf(len, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }

    private class TestContext(private val rootDir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = rootDir
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply {
            nativeLibraryDir = File(rootDir, "lib").apply { mkdirs() }.absolutePath
        }
    }
}
