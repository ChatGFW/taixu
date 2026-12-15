package top.wkbin.taixu.runtime.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/**
 * 原生 SAF 文档提供器（对齐 Twoyi 0.7.5 `TwoyiDocumentsProvider` 与 Termux 文件侧栏体验）：
 * 在系统「文件」App 与第三方代码编辑器中直接挂载太墟 `workspace/`（可读写）及 `trajectories/`、`logs/`（只读）。
 * 全程采用 `ParcelFileDescriptor.open` 内核文件描述符直传，不在 Java 堆缓冲整份文件。
 */
class TaiXuDocumentsProvider : DocumentsProvider() {

    private val paths: TaiXuDocumentPaths by lazy {
        val ctx = checkNotNull(context) { "Provider context unavailable" }
        TaiXuDocumentPaths(ctx.filesDir)
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(cols)
        val appLabel = context?.applicationInfo?.let { context?.packageManager?.getApplicationLabel(it)?.toString() }
            ?.takeIf { it.isNotBlank() } ?: "太墟"
        val iconRes = context?.applicationInfo?.icon ?: 0
        val maintDistro = context?.filesDir?.let { RootfsMaintenanceState.activeDistroId(it) }
        val summary = if (maintDistro != null) {
            "RootFS 维护模式（$maintDistro · 已锁定容器）"
        } else {
            "工作区与分身诊断轨迹"
        }
        cursor.newRow().apply {
            add(Root.COLUMN_ROOT_ID, TaiXuDocumentPaths.ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, TaiXuDocumentPaths.ROOT_DOC_ID)
            add(Root.COLUMN_TITLE, appLabel)
            add(Root.COLUMN_SUMMARY, summary)
            add(
                Root.COLUMN_FLAGS,
                Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY,
            )
            add(Root.COLUMN_MIME_TYPES, "*/*")
            if (iconRes != 0) add(Root.COLUMN_ICON, iconRes)
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        when (val resolved = paths.resolve(documentId)) {
            TaiXuDocumentPaths.ResolvedDoc.VirtualRoot -> includeVirtualRoot(cursor)
            is TaiXuDocumentPaths.ResolvedDoc.Entry -> {
                if (!resolved.file.exists()) throw FileNotFoundException("文件不存在：$documentId")
                includeEntry(cursor, resolved)
            }
        }
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        when (val parent = paths.resolve(parentDocumentId)) {
            TaiXuDocumentPaths.ResolvedDoc.VirtualRoot -> {
                for (domain in paths.domains) {
                    domain.dir.mkdirs()
                    includeEntry(
                        cursor,
                        TaiXuDocumentPaths.ResolvedDoc.Entry(
                            documentId = domain.key,
                            domain = domain,
                            file = domain.dir.canonicalFile,
                            isDomainRoot = true,
                        ),
                    )
                }
            }
            is TaiXuDocumentPaths.ResolvedDoc.Entry -> {
                if (!parent.file.isDirectory) throw FileNotFoundException("不是目录：$parentDocumentId")
                val children = parent.file.listFiles().orEmpty()
                    .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                for (child in children) {
                    val docId = runCatching { paths.documentIdFor(parent.domain, child) }.getOrNull() ?: continue
                    includeEntry(
                        cursor,
                        TaiXuDocumentPaths.ResolvedDoc.Entry(
                            documentId = docId,
                            domain = parent.domain,
                            file = child.canonicalFile,
                            isDomainRoot = false,
                        ),
                    )
                }
            }
        }
        return cursor
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        runCatching { paths.isChildDocument(parentDocumentId, documentId) }.getOrDefault(false)

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        val entry = paths.resolve(documentId) as? TaiXuDocumentPaths.ResolvedDoc.Entry
            ?: throw FileNotFoundException("根目录不可作为文件打开")
        if (!entry.file.isFile) throw FileNotFoundException("目标不是普通文件：$documentId")
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        val wantsWrite = (accessMode and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 ||
            (accessMode and ParcelFileDescriptor.MODE_READ_WRITE) != 0 ||
            (accessMode and ParcelFileDescriptor.MODE_TRUNCATE) != 0 ||
            (accessMode and ParcelFileDescriptor.MODE_APPEND) != 0
        if (wantsWrite && !entry.domain.writable) {
            throw SecurityException("诊断与轨迹目录为只读：$documentId")
        }
        return ParcelFileDescriptor.open(entry.file, accessMode)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = requireWritableEntry(parentDocumentId)
        if (!parent.file.isDirectory) throw FileNotFoundException("父节点不是目录：$parentDocumentId")
        val cleanName = paths.sanitizeChildName(displayName)
        val target = resolveUniqueChild(parent.file, cleanName, isDir = mimeType == Document.MIME_TYPE_DIR)
        val ok = if (mimeType == Document.MIME_TYPE_DIR) target.mkdir() else target.createNewFile()
        if (!ok) throw FileNotFoundException("创建文档失败：$cleanName")
        return paths.documentIdFor(parent.domain, target)
    }

    override fun deleteDocument(documentId: String) {
        val entry = requireWritableEntry(documentId)
        if (entry.isDomainRoot) throw SecurityException("禁止删除顶层工作区根")
        if (!entry.file.exists()) throw FileNotFoundException("文档不存在：$documentId")
        if (!entry.file.deleteRecursively()) throw FileNotFoundException("删除失败：$documentId")
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val entry = requireWritableEntry(documentId)
        if (entry.isDomainRoot) throw SecurityException("禁止重命名顶层工作区根")
        val parentDir = entry.file.parentFile ?: throw FileNotFoundException("父目录不可用")
        val cleanName = paths.sanitizeChildName(displayName)
        val dest = File(parentDir, cleanName)
        if (dest.exists()) throw FileNotFoundException("目标名称已存在：$cleanName")
        if (!entry.file.renameTo(dest)) throw FileNotFoundException("重命名失败：$cleanName")
        return paths.documentIdFor(entry.domain, dest)
    }

    private fun requireWritableEntry(documentId: String): TaiXuDocumentPaths.ResolvedDoc.Entry {
        val entry = paths.resolve(documentId) as? TaiXuDocumentPaths.ResolvedDoc.Entry
            ?: throw SecurityException("虚拟根不支持直接修改，请进入 workspace 目录操作")
        if (!entry.domain.writable) throw SecurityException("只读目录禁止写入：$documentId")
        return entry
    }

    private fun resolveUniqueChild(parent: File, name: String, isDir: Boolean): File {
        var candidate = File(parent, name)
        if (!candidate.exists()) return candidate
        val stem = if (isDir) name else name.substringBeforeLast('.', name)
        val ext = if (isDir || '.' !in name) "" else ".${name.substringAfterLast('.')}"
        for (i in 1..99) {
            candidate = File(parent, "$stem ($i)$ext")
            if (!candidate.exists()) return candidate
        }
        return File(parent, "$stem-${System.currentTimeMillis()}$ext")
    }

    private fun includeVirtualRoot(cursor: MatrixCursor) {
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, TaiXuDocumentPaths.ROOT_DOC_ID)
            add(Document.COLUMN_DISPLAY_NAME, "太墟")
            add(Document.COLUMN_SIZE, 0L)
            add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
            add(Document.COLUMN_FLAGS, 0)
        }
    }

    private fun includeEntry(cursor: MatrixCursor, entry: TaiXuDocumentPaths.ResolvedDoc.Entry) {
        val file = entry.file
        val isDir = file.isDirectory
        val mime = if (isDir) Document.MIME_TYPE_DIR else mimeTypeForFile(file)
        var flags = 0
        if (entry.domain.writable) {
            if (isDir) {
                flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
            } else {
                flags = flags or Document.FLAG_SUPPORTS_WRITE
            }
            if (!entry.isDomainRoot) {
                flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
            }
        }
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, entry.documentId)
            add(Document.COLUMN_DISPLAY_NAME, if (entry.isDomainRoot) entry.domain.title else file.name)
            add(Document.COLUMN_SIZE, if (isDir) 0L else file.length())
            add(Document.COLUMN_MIME_TYPE, mime)
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    private fun mimeTypeForFile(file: File): String {
        val ext = file.extension.lowercase()
        if (ext == "jsonl" || ext == "md" || ext == "kt" || ext == "kts" || ext == "toml" || ext == "sh" || ext == "log") {
            return "text/plain"
        }
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private companion object {
        val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
        )
        val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
        )
    }
}
