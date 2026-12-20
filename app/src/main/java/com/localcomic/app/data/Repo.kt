package com.localcomic.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.localcomic.app.comic.ComicSource
import com.localcomic.app.comic.ScanHit
import com.localcomic.app.comic.ScanNode
import com.localcomic.app.comic.Scanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 全局漫画仓库：元数据与进度存 filesDir/library.json，漫画本体只保存 URI。
 */
object Repo {

    private const val FILE_NAME = "library.json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private var persistJob: Job? = null

    private val _data = MutableStateFlow(AppData())
    val data: StateFlow<AppData> = _data.asStateFlow()

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        load()
    }

    // ---------------- 持久化 ----------------

    private fun storeFile(): File = File(appContext.filesDir, FILE_NAME)

    private fun load() {
        runCatching {
            val f = storeFile()
            if (f.exists()) AppData.fromJson(JSONObject(f.readText())) else null
        }.getOrNull()?.let { data ->
            val merged = mergeSameSeries(data.comics)
            if (merged.size != data.comics.size) {
                _data.value = data.copy(comics = merged)
                persist()
            } else {
                _data.value = data
            }
        }
    }

    /**
     * 老版本把「同一个系列的多个 cbz」（`最棒的她们 第01話.cbz` … `第08話.cbz`）各存了一条，
     * 升级后打开时顺手合回一本，不用重新扫描 / 重新导入。
     */
    private fun mergeSameSeries(comics: List<Comic>): List<Comic> {
        val zips = comics.filter { it.type == "zip" && it.uri.isNotBlank() }
        if (zips.size < 2) return comics
        val groups = zips
            .groupBy { parentOf(it.uri) to ComicSource.seriesKey(it.title) }
            .filter { (k, list) -> k.second.isNotBlank() && list.size >= 2 }
        if (groups.isEmpty()) return comics

        val dropped = HashSet<String>()
        val merged = ArrayList<Comic>()
        groups.forEach { (key, list) ->
            val ordered = list.sortedWith(compareBy(ComicSource.naturalOrder) { it.title })
            if (ordered.size < 2) return@forEach
            dropped.addAll(ordered.map { it.id })
            val first = ordered.first()
            merged.add(
                first.copy(
                    id = "${key.first}#${key.second}",
                    uri = ordered.joinToString("\n") { it.uri },
                    title = ComicSource.seriesPrefix(first.title).ifBlank { first.title },
                    type = "multi",
                    sizeBytes = ordered.fold(0L) { acc, c -> acc + c.sizeBytes },
                    chapterCount = ordered.size
                )
            )
        }
        if (dropped.isEmpty()) return comics
        return comics.filterNot { it.id in dropped } + merged
    }

    /** 文件 uri 所在目录（解码后的路径，便于判断是不是同一个文件夹里的） */
    private fun parentOf(uri: String): String =
        ComicSource.uriPath(uri).substringBeforeLast('/', "")

    private fun persist() {
        persistJob?.cancel()
        val snapshot = _data.value
        persistJob = scope.launch { writeSnapshot(snapshot) }
    }

    private fun persistSoon() {
        persistJob?.cancel()
        val snapshot = _data.value
        persistJob = scope.launch {
            delay(600)
            writeSnapshot(snapshot)
        }
    }

    private fun writeSnapshot(snapshot: AppData) {
        runCatching {
            val tmp = File(appContext.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(snapshot.toJson().toString())
            tmp.renameTo(storeFile())
        }
    }

    private fun update(soon: Boolean = false, block: (AppData) -> AppData) {
        _data.value = block(_data.value)
        if (soon) persistSoon() else persist()
    }

    // ---------------- 漫画 ----------------

    fun comic(id: String?): Comic? = id?.let { cid -> _data.value.comics.firstOrNull { it.id == cid } }

    fun setSortMode(mode: SortMode) = update { it.copy(sortMode = mode) }

    fun setReader(settings: ReaderSettings) = update { it.copy(reader = settings) }

    fun toggleFavorite(id: String) = update { d ->
        d.copy(comics = d.comics.map { if (it.id == id) it.copy(favorite = !it.favorite) else it })
    }

    fun updateComic(id: String, block: (Comic) -> Comic) = update { d ->
        d.copy(comics = d.comics.map { if (it.id == id) block(it) else it })
    }

    fun deleteComic(id: String) = update { d ->
        d.copy(comics = d.comics.filterNot { it.id == id })
    }

    fun openForRead(id: String) = update(soon = true) { d ->
        d.copy(
            comics = d.comics.map {
                if (it.id == id) it.copy(
                    readCount = it.readCount + 1,
                    lastReadAt = System.currentTimeMillis()
                ) else it
            }
        )
    }

    /** 记录进度（翻页高频调用，600ms 合并写盘） */
    fun saveProgress(
        id: String,
        chapterIndex: Int,
        pageIndex: Int,
        progress: Float,
        pageCount: Int,
        chapterCount: Int
    ) = update(soon = true) { d ->
        d.copy(
            comics = d.comics.map {
                if (it.id == id) it.copy(
                    chapterIndex = chapterIndex,
                    pageIndex = pageIndex,
                    readProgress = progress,
                    pageCount = if (pageCount > 0) pageCount else it.pageCount,
                    chapterCount = if (chapterCount > 0) chapterCount else it.chapterCount,
                    lastReadAt = System.currentTimeMillis()
                ) else it
            }
        )
    }

    // ---------------- 扫描 ----------------

    data class ScanResult(val added: Int, val total: Int)

    fun rememberFolder(treeUri: Uri, name: String?) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        update { it.copy(folderUri = treeUri.toString(), folderName = name) }
    }

    suspend fun scanFolder(onProgress: (Int) -> Unit = {}): ScanResult = withContext(Dispatchers.IO) {
        val uriStr = _data.value.folderUri
            ?: return@withContext ScanResult(0, _data.value.comics.size)
        val tree = DocumentFile.fromTreeUri(appContext, Uri.parse(uriStr))
            ?: return@withContext ScanResult(0, _data.value.comics.size)

        val hits = Scanner.scan(DocNode(tree), tree.name ?: "存储文件夹", onProgress)
        val found = hits.map { hit -> toComic(hit) }

        val existing = _data.value.comics.map { it.id }.toSet()
        val newOnes = found.filter { it.id !in existing }.distinctBy { it.id }
        // 合并成一本的书（同一个系列的多个 cbz），组成它的文件可能变了（新增 / 删掉一话），
        // 每次扫描都用新结果刷新它的清单，否则新加的章节读不到。
        val freshById = found.associateBy { it.id }
        // 合并成一本之后，把「原来各算一本、现在已被包进这本书里」的旧条目清掉，
        // 否则同一本漫画会在书架上多留一条记录。每次扫描都做，之前留下的重复条目也会被清掉。
        // 注意：目录树的 uri 是 .../tree/xxx，子文件的 uri 是 .../document/xxx（或 tree 带 document 段），
        // 直接比字符串前缀会漏掉旧条目，所以按解码后的文档路径判断「在不在这个目录下」。
        val newIds = newOnes.map { it.id }.toSet()
        // 「一本多话」的书：整层目录（folder）或那一堆 cbz 所在目录（multi）里的旧条目都该清掉
        val folderRoots = hits.filter { it.type == "folder" }.map { it.node.nodeId } +
            hits.filter { it.type == "multi" }.map { it.parent }
        val toDrop = if (folderRoots.isEmpty()) emptySet() else _data.value.comics
            .filter { c -> c.id !in newIds && folderRoots.any { ComicSource.isInside(c.uri, it) } }
            .map { it.id }
            .toSet()

        val refreshed = _data.value.comics.map { c ->
            val f = freshById[c.id]
            if (f != null && f.type == "multi") c.copy(
                uri = f.uri,
                title = f.title,
                sizeBytes = f.sizeBytes,
                modifiedAt = f.modifiedAt,
                chapterCount = f.chapterCount
            ) else c
        }

        if (newOnes.isNotEmpty() || toDrop.isNotEmpty() || refreshed != _data.value.comics) {
            update { d ->
                d.copy(comics = refreshed.filterNot { it.id in toDrop } + newOnes)
            }
        }
        ScanResult(newOnes.size, _data.value.comics.size)
    }

    /** SAF 节点适配：让扫描规则跑在 DocumentFile 上 */
    private class DocNode(private val doc: DocumentFile) : ScanNode {
        override val nodeName: String? get() = doc.name
        override val nodeIsDir: Boolean get() = doc.isDirectory
        override val nodeId: String get() = doc.uri.toString()
        override val nodeSize: Long get() = runCatching { doc.length() }.getOrDefault(0L)
        override val nodeModified: Long get() = runCatching { doc.lastModified() }.getOrDefault(0L)
        override fun nodeChildren(): List<ScanNode> =
            runCatching { doc.listFiles().toList() }.getOrDefault(emptyList()).map { DocNode(it) }
    }

    private fun toComic(hit: ScanHit): Comic {
        // 同一系列的多个 cbz 合成的一本：id 由「目录 + 系列名」得出，uri 是这些文件拼起来的清单
        if (hit.type == "multi" && hit.parts.isNotEmpty()) {
            return Comic(
                id = hit.node.nodeId,
                uri = hit.parts.joinToString("\n") { it.nodeId },
                title = hit.node.nodeName?.trim().orEmpty().ifBlank { "未命名" },
                type = "multi",
                sizeBytes = hit.parts.fold(0L) { acc, n -> acc + n.nodeSize },
                addedAt = System.currentTimeMillis(),
                modifiedAt = hit.parts.maxOfOrNull { it.nodeModified } ?: 0L,
                chapterCount = hit.parts.size,
                folder = hit.folder
            )
        }
        val name = hit.node.nodeName ?: "未命名"
        return Comic(
            id = hit.node.nodeId,
            uri = hit.node.nodeId,
            title = name.substringBeforeLast('.').trim().ifBlank { name },
            type = hit.type,
            sizeBytes = hit.node.nodeSize,
            addedAt = System.currentTimeMillis(),
            modifiedAt = hit.node.nodeModified,
            folder = hit.folder
        )
    }


    /**
     * 手动选文件导入：压缩包 / PDF 各自成书，图片合成一本。
     * 一次选中同一个系列的多个 cbz（`最棒的她们 第01話.cbz` … `第08話.cbz`）时合成一本，
     * 不再一本书变八本。
     */
    suspend fun importUris(uris: List<Uri>): ScanResult = withContext(Dispatchers.IO) {
        val found = mutableListOf<Comic>()
        val images = mutableListOf<Uri>()
        var firstImageName = ""
        // 选中的 cbz：uri + 名字 + 大小，稍后再按系列名分组
        val zips = mutableListOf<Triple<String, String, Long>>()

        for (uri in uris) {
            val df = DocumentFile.fromSingleUri(appContext, uri)
            val name = df?.name ?: uri.lastPathSegment ?: continue
            when {
                ComicSource.isZipName(name) -> {
                    runCatching {
                        appContext.contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    zips.add(
                        Triple(
                            uri.toString(),
                            name,
                            runCatching { df?.length() ?: 0L }.getOrDefault(0L)
                        )
                    )
                }

                ComicSource.isPdfName(name) -> {
                    runCatching {
                        appContext.contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    found.add(
                        Comic(
                            id = uri.toString(), uri = uri.toString(),
                            title = name.substringBeforeLast('.'), type = "pdf",
                            sizeBytes = runCatching { df?.length() ?: 0L }.getOrDefault(0L),
                            addedAt = System.currentTimeMillis(),
                            modifiedAt = runCatching { df?.lastModified() ?: 0L }.getOrDefault(0L)
                        )
                    )
                }

                ComicSource.isImage(name) -> {
                    if (images.isEmpty()) firstImageName = name.substringBeforeLast('.')
                    images.add(uri)
                }
            }
        }

        // 同一个系列的多个 cbz → 一本（id 用文件清单的摘要，重复导入不会多出一条）
        val zipGroups = zips.groupBy { ComicSource.seriesKey(it.second) }
            .filter { (key, list) -> key.isNotBlank() && list.size >= 2 }
        val groupedUris = zipGroups.values.flatten().map { it.first }.toSet()

        zips.forEach { (uri, name, size) ->
            if (uri in groupedUris) return@forEach
            found.add(
                Comic(
                    id = uri, uri = uri,
                    title = name.substringBeforeLast('.'), type = "zip",
                    sizeBytes = size,
                    addedAt = System.currentTimeMillis()
                )
            )
        }

        zipGroups.values.forEach { list ->
            val ordered = list.sortedWith(
                compareBy(ComicSource.naturalOrder) { it.second }
            )
            val uris = ordered.map { it.first }
            val joined = uris.joinToString("\n")
            found.add(
                Comic(
                    id = "multi:" + ComicSource.md5(joined),
                    uri = joined,
                    title = ComicSource.seriesPrefix(ordered.first().second)
                        .ifBlank { ordered.first().second.substringBeforeLast('.') },
                    type = "multi",
                    sizeBytes = ordered.sumOf { it.third },
                    addedAt = System.currentTimeMillis(),
                    chapterCount = ordered.size
                )
            )
        }

        if (images.isNotEmpty()) {
            found.add(
                Comic(
                    id = "images:" + ComicSource.md5(images.joinToString("\n") { it.toString() }),
                    uri = images.joinToString("\n") { it.toString() },
                    title = firstImageName.ifBlank { "图片漫画" },
                    type = "images",
                    addedAt = System.currentTimeMillis(),
                    modifiedAt = System.currentTimeMillis()
                )
            )
        }

        val existing = _data.value.comics.map { it.id }.toSet()
        val newOnes = found.filter { it.id !in existing }
        if (newOnes.isNotEmpty()) update { d -> d.copy(comics = d.comics + newOnes) }
        ScanResult(newOnes.size, _data.value.comics.size)
    }

    suspend fun pruneMissing(): Int = withContext(Dispatchers.IO) {
        val gone = _data.value.comics.filter { c ->
            val ok = runCatching {
                when {
                    c.type == "folder" ->
                        DocumentFile.fromTreeUri(appContext, Uri.parse(c.uri))?.exists() == true
                    // 合并的一本：只要第一个文件还在就算还在，少一话不至于整本消失
                    c.type == "multi" -> {
                        val first = c.uri.split('\n').firstOrNull { it.isNotBlank() }
                        if (first == null) false
                        else appContext.contentResolver.openFileDescriptor(Uri.parse(first), "r")
                            ?.use { true } ?: false
                    }
                    else -> appContext.contentResolver.openFileDescriptor(Uri.parse(c.uri), "r")
                        ?.use { true } ?: false
                }
            }.getOrDefault(false)
            !ok
        }
        if (gone.isNotEmpty()) {
            val ids = gone.map { it.id }.toSet()
            update { d -> d.copy(comics = d.comics.filterNot { it.id in ids }) }
        }
        gone.size
    }
}
