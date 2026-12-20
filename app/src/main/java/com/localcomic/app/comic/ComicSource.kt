package com.localcomic.app.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.localcomic.app.data.Comic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** 漫画来源类型 */
enum class ComicType(val key: String, val label: String) {
    ZIP("zip", "CBZ"),
    FOLDER("folder", "文件夹"),
    IMAGES("images", "图片"),
    PDF("pdf", "PDF"),

    /** 同一系列的多个 cbz（`最棒的她们 第01話.cbz` … `第08話.cbz`）合成的一本 */
    MULTI("multi", "合集");

    companion object {
        fun of(key: String): ComicType = entries.firstOrNull { it.key == key } ?: FOLDER
        fun ofFileName(name: String): ComicType? = when (name.substringAfterLast('.', "").lowercase()) {
            "cbz", "zip" -> ZIP
            "pdf" -> PDF
            "jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif", "jfif" -> IMAGES
            else -> null
        }
    }
}

/** 一话/一卷在整本里的页范围 */
data class ComicChapter(val title: String, val start: Int, val count: Int) {
    val end: Int get() = start + count
}

/** 一页的引用：zip 里是条目名，文件夹/图片是 uri，pdf 是页号
 *
 *  [zipUri] 不为空时表示这一页来自「文件夹里某个 cbz」（一本漫画里既有图片目录又有压缩包），
 *  读取时要打开那个压缩包，而不是当前 comic 的压缩包。
 */
data class PageRef(val key: String, val name: String, val zipUri: String = "")

data class ComicDoc(
    val type: ComicType,
    val pages: List<PageRef>,
    val chapters: List<ComicChapter>
) {
    val pageCount: Int get() = pages.size
    fun chapterOf(page: Int): Int {
        for (i in chapters.indices) {
            if (page >= chapters[i].start && page < chapters[i].end) return i
        }
        return 0
    }
}

/**
 * 各种来源的清单解析：
 * - CBZ / ZIP：把文件复制到私有缓存后用 ZipFile 随机读（content:// 不能直接随机访问）
 * - 文件夹：一层目录＝一话，直接放在根目录的图算第一话
 * - 多选图片：全部图片算一话
 * - PDF：按页
 */
object ComicSource {

    val IMAGE_EXT = setOf(
        "jpg", "jpeg", "jpe", "png", "webp", "bmp", "gif",
        "heic", "heif", "avif", "jfif", "tif", "tiff"
    )

    fun isImage(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXT

    fun isZipName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in setOf("cbz", "zip")

    fun isPdfName(name: String): Boolean =
        name.substringAfterLast('.', "").equals("pdf", true)

    /** 文件头判断，防止后缀乱写 */
    fun isZipHeader(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
            head[2] == 0x03.toByte() && head[3] == 0x04.toByte()

    fun isPdfHeader(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() &&
            head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()

    /** 自然排序：2 < 10，忽略大小写和后缀 */
    val naturalOrder: Comparator<String> = Comparator { a, b -> compareNatural(a, b) }

    fun compareNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val cmp = na.compareTo(nb)
                if (cmp != 0) return cmp
                i = ei
                j = ej
                continue
            }
            val la = ca.lowercaseChar()
            val lb = cb.lowercaseChar()
            if (la != lb) return la.compareTo(lb)
            i++
            j++
        }
        return (a.length - i) - (b.length - j)
    }

    /** 由「目录/文件」名列表切分章节：同一层目录算一话 */
    fun groupChapters(entries: List<String>): List<ComicChapter> {
        if (entries.isEmpty()) return emptyList()
        val clean = entries.map { it.trimStart('.', '/') }
        val firstSegments = clean.map { it.substringBefore('/', "") }
        val hasFolder = firstSegments.any { it.isNotEmpty() } && firstSegments.toSet().size > 1
        if (!hasFolder) {
            val only = firstSegments.toSet().firstOrNull()
            val title = if (only.isNullOrEmpty()) "全一话" else only
            return listOf(ComicChapter(title, 0, clean.size))
        }
        val out = ArrayList<ComicChapter>()
        var i = 0
        while (i < clean.size) {
            val seg = firstSegments[i]
            var j = i
            while (j < clean.size && firstSegments[j] == seg) j++
            out.add(
                ComicChapter(
                    title = seg.ifEmpty { "第 ${out.size + 1} 话" },
                    start = i,
                    count = j - i
                )
            )
            i = j
        }
        return out
    }

    // ---------------- 系列名（书名） ----------------

    /**
     * 名字里「章节号」的位置：`第01話` / `01` / `ch01` / `vol.3` / `第一话`。
     * 纯数字要挨着分隔符或结尾才算章节号，避免把「5等分的新娘」「20世纪少年」这种书名切坏。
     */
    private val seriesMarker = Regex(
        "第\\s*[0-9０-９零〇一二三四五六七八九十百千万]+\\s*[话話章卷集部篇节節回]|" +
            "(?i)(?:^|[\\s._\\-—·\\[(【（])(?:ch|chap|chapter|ep|episode|vol|v)\\s*[.\\-]?\\s*\\d+|" +
            "(?:^|[\\s._\\-—·\\[(【（])\\d{1,4}(?=$|[\\s._\\-—·\\])】）]|\\s*[话話章卷集部篇节節回])|" +
            "(?<!\\d)\\d{1,4}$"
    )

    /**
     * 名字里「系列名」那一段 —— 章节号之前的书名。
     * `最棒的她们 第01話` → `最棒的她们`；`火影02` → `火影`；`第01話` → 空（本身就是章节名）。
     */
    fun seriesPrefix(name: String): String {
        val base = name.substringBeforeLast('.', name).trim()
        val m = seriesMarker.find(base) ?: return ""
        return base.substring(0, m.range.first)
            .trim()
            .trim('_', '-', '—', '–', '·', ' ', '.', '、', ',', '，')
    }

    /** 归一化的系列名：`最棒的她们 第01話` 和 `最棒的她们 第2话` 得到同一个 key */
    fun seriesKey(name: String): String = normalizeKey(seriesPrefix(name))

    private fun normalizeKey(s: String): String = s
        .map { if (it in '０'..'９') ('0' + (it - '０')) else it }
        .joinToString("")
        .lowercase()
        .filterNot { it.isWhitespace() || it in "_-—–·、,，.。'\"()[]【】（）" }

    /** 一话的显示名：去掉系列名，只留 `第01話` 这种尾巴；去掉后为空就保留原名 */
    fun chapterTitleOf(name: String): String {
        val base = name.substringBeforeLast('.', name).trim()
        val prefix = seriesPrefix(name)
        if (prefix.isEmpty()) return base
        val rest = base.removePrefix(prefix).trim().trim('-', '_', '—', '·', ' ', '.')
        return rest.ifBlank { base }
    }

    // ---------------- 清单 ----------------

    suspend fun docOf(context: Context, comic: Comic): ComicDoc = withContext(Dispatchers.IO) {
        when (ComicType.of(comic.type)) {
            ComicType.ZIP -> {
                val file = cacheZip(context, comic)
                val zf = ZipFile(file)
                try {
                    zipDoc(zf)
                } finally {
                    zf.close()
                }
            }

            ComicType.FOLDER -> {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(comic.uri))
                if (root == null) ComicDoc(ComicType.FOLDER, emptyList(), emptyList())
                else folderDoc(context, root)
            }

            ComicType.MULTI -> multiDoc(context, comic)

            ComicType.IMAGES -> {
                val pages = comic.uri.split('\n')
                    .filter { it.isNotBlank() }
                    .sortedWith(compareBy(naturalOrder) { it.substringAfterLast('/') })
                    .map { PageRef(it, it.substringAfterLast('/')) }
                ComicDoc(
                    ComicType.IMAGES, pages,
                    listOf(ComicChapter("全一话", 0, pages.size))
                )
            }

            ComicType.PDF -> {
                val count = pdfPageCount(context, comic.uri)
                val pages = (0 until count).map { PageRef("pdf:$it", "第 ${it + 1} 页") }
                ComicDoc(ComicType.PDF, pages, listOf(ComicChapter("全一话", 0, count)))
            }
        }
    }

    /**
     * 一本由多个 cbz 组成的漫画：comic.uri 是这些文件 uri 用换行拼起来的，
     * 一个 cbz 算一话，章节名取去掉系列名后的 `第01話`，顺序自然排序。
     */
    fun multiDoc(context: Context, comic: Comic): ComicDoc {
        val chapters = ArrayList<Pair<String, List<PageRef>>>()
        comic.uri.split('\n').filter { it.isNotBlank() }.forEach { u ->
            val name = runCatching { DocumentFile.fromSingleUri(context, Uri.parse(u))?.name }
                .getOrNull() ?: u.substringAfterLast('/')
            if (!isZipName(name)) return@forEach
            val pages = zipPages(context, u, 0L) ?: return@forEach
            if (pages.isNotEmpty()) chapters.add(chapterTitleOf(name) to pages)
        }
        return buildFolderDoc(emptyList(), chapters, ComicType.MULTI)
    }

    fun zipDoc(zf: ZipFile): ComicDoc {
        val names = zf.entries().toList()
            .filter { !it.isDirectory && isImage(it.name) }
            .map { it.name }
            .sortedWith(naturalOrder)
        val pages = names.map { PageRef(it, it.substringAfterLast('/')) }
        return ComicDoc(ComicType.ZIP, pages, groupChapters(names))
    }

    /**
     * 文件夹＝一本漫画，里面每一层目录算一话；
     * 根目录里直接放的 cbz/zip 也算一话（同一本漫画有的话是图片、有的话是压缩包）。
     */
    fun folderDoc(context: Context, root: DocumentFile): ComicDoc {
        val children = runCatching { root.listFiles().toList() }.getOrDefault(emptyList())
        val direct = children
            .filter { !it.isDirectory && isImage(it.name.orEmpty()) }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
            .map { PageRef(it.uri.toString(), it.name ?: "") }

        val chapters = ArrayList<Pair<String, List<PageRef>>>()

        children.filter { it.isDirectory }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
            .forEach { dir ->
                val imgs = collectImages(dir, 3)
                if (imgs.isNotEmpty()) {
                    val name = dir.name ?: "未命名"
                    chapters.add(
                        chapterTitleOf(name) to imgs.map { PageRef(it.uri.toString(), it.name ?: "") }
                    )
                }
            }

        children.filter { !it.isDirectory && isZipName(it.name.orEmpty()) }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
            .forEach { f ->
                val pages = zipPagesOf(context, f) ?: return@forEach
                if (pages.isNotEmpty()) chapters.add(chapterTitleOf(f.name.orEmpty()) to pages)
            }

        return buildFolderDoc(direct, chapters)
    }

    /**
     * 把「根目录散图 + 若干话」拼成一本，章节按名字自然排序（第1话 < 第2话 < 第10话）。
     *
     * 同一话既放了图片目录又放了 cbz（`第一话的图片/` + `第一话.cbz`）时只算一话 ——
     * 这是同一段内容的两种形态，不是两话；保留页数多的那份，页数一样多时留图片目录。
     */
    fun buildFolderDoc(
        direct: List<PageRef>,
        chapters: List<Pair<String, List<PageRef>>>,
        type: ComicType = ComicType.FOLDER
    ): ComicDoc {
        val pages = ArrayList<PageRef>()
        val chs = ArrayList<ComicChapter>()
        if (direct.isNotEmpty()) {
            pages.addAll(direct)
            chs.add(ComicChapter("第 1 话", 0, direct.size))
        }
        val merged = ArrayList<Pair<String, List<PageRef>>>()
        for (item in chapters) {
            if (item.second.isEmpty()) continue
            val dup = merged.indexOfFirst { sameChapter(it.first, item.first) || sameContent(it, item) }
            if (dup < 0) {
                merged.add(item)
            } else {
                val old = merged[dup]
                val winner = if (item.second.size > old.second.size) item.second else old.second
                val title = if (titleClean(item.first) < titleClean(old.first)) item.first else old.first
                merged[dup] = title to winner
            }
        }
        merged.sortedWith(compareBy(naturalOrder) { it.first }).forEach { (title, list) ->
            val start = pages.size
            pages.addAll(list)
            chs.add(ComicChapter(cleanTitle(title).ifBlank { "第 ${chs.size + 1} 话" }, start, list.size))
        }
        return ComicDoc(type, pages, chs)
    }

    /**
     * 章节名归一化：去扩展名、空白与标点、去掉「的图片 / 漫画 / 原图 / 高清」这类描述性尾巴。
     * `第一话的图片` 和 `第一话.cbz` 归一化后都是 `第一话`，用来判断是不是同一话。
     */
    fun chapterKey(name: String): String {
        var s = name.substringBeforeLast('.', name)
            .map { if (it in '０'..'９') ('0' + (it - '０')) else it }
            .joinToString("")
            .lowercase()
            .filterNot { it.isWhitespace() || it in "_-—–·、,，.。'\"()[]【】" }
        // 描述性尾巴可能叠着好几层：「第一话的图片扫描版」
        var changed = true
        while (changed) {
            changed = false
            for (tail in noiseTails) {
                if (s.length > tail.length && s.endsWith(tail)) {
                    s = s.dropLast(tail.length)
                    changed = true
                    break
                }
            }
        }
        return s
    }

    private val noiseTails = listOf(
        "的图片", "的圖片", "图片", "圖片", "原图", "原圖", "扫图", "掃圖",
        "漫画", "漫畫", "高清", "打包", "整合", "完整版", "全集"
    )

    /**
     * 页数一样多、名字有包含关系、且一份来自 cbz、一份来自图片目录 → 也是同一话。
     * 用在「图片放在 系列目录/第01話/ 里、cbz 放在系列目录里」这种名字对不齐的情况。
     * 两边都是压缩包或都是图片目录时不靠页数猜，避免把「页数刚好相同的两话」并掉。
     */
    private fun sameContent(
        a: Pair<String, List<PageRef>>,
        b: Pair<String, List<PageRef>>
    ): Boolean {
        if (a.second.size != b.second.size || a.second.isEmpty()) return false
        val aZip = a.second.all { it.zipUri.isNotEmpty() }
        val bZip = b.second.all { it.zipUri.isNotEmpty() }
        if (aZip == bZip) return false
        val ka = chapterKey(a.first)
        val kb = chapterKey(b.first)
        if (minOf(ka.length, kb.length) < 2) return false
        return ka.contains(kb) || kb.contains(ka)
    }

    /** 显示用标题：`第一话.cbz` 这种把扩展名去掉 */
    fun cleanTitle(title: String): String {
        val t = title.trim()
        val base = if (isZipName(t) || isPdfName(t) || isImage(t)) t.substringBeforeLast('.', t).trim() else t
        return base.ifBlank { t }
    }

    /** 标题「干净度」：越小越干净（没有多余描述词），用来在重复的两份里挑显示名 */
    private fun titleClean(title: String): Int =
        cleanTitle(title).length - chapterKey(title).length

    /**
     * 两个名字是不是同一话：
     * 归一化后相同；或者一方只是在前面多了系列名（`斗破苍穹 第1话` vs `第1话`）。
     * 多出来的部分里如果还有别的章节编号（`第1话-第2话`）就不算同一话，避免把两话合并掉。
     */
    fun sameChapter(a: String, b: String): Boolean {
        val ka = chapterKey(a)
        val kb = chapterKey(b)
        if (ka.isEmpty() || kb.isEmpty()) return false
        if (ka == kb) return true
        val long = if (ka.length >= kb.length) ka else kb
        val short = if (ka.length >= kb.length) kb else ka
        if (!long.endsWith(short)) return false
        val prefix = long.dropLast(short.length)
        return prefix.length <= 16 && !chapterMarker.containsMatchIn(prefix)
    }

    private val chapterMarker = Regex(
        "第?\\s*[0-9]+\\s*[话話章卷集部篇节節]|(?i)(ch|chap|chapter|ep|episode|vol)\\s*\\d+"
    )

    /** 从 SAF uri 里取出文档路径（tree/ 或 document/ 后半段，解码后小写） */
    fun uriPath(uri: String): String {
        val raw = when {
            uri.contains("/tree/") -> uri.substringAfter("/tree/")
            uri.contains("/document/") -> uri.substringAfter("/document/")
            else -> uri
        }
        val decoded = runCatching {
            java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(raw)
        return decoded.trimEnd('/').lowercase()
    }

    /** [uri] 是不是在 [rootUri] 这个目录下面（同一个文件夹里扫出来的旧条目） */
    fun isInside(uri: String, rootUri: String): Boolean {
        val p = uriPath(uri)
        val r = uriPath(rootUri)
        return r.isNotEmpty() && p != r && p.startsWith("$r/")
    }

    /** 读一个 cbz 里的图片页（按条目名自然排序） */
    private fun zipPagesOf(context: Context, file: DocumentFile): List<PageRef>? =
        zipPages(context, file.uri.toString(), runCatching { file.length() }.getOrDefault(0L))

    /** 读一个 cbz uri 里的图片页；页上记着 zipUri，读图时才知道去开哪个压缩包 */
    private fun zipPages(context: Context, uri: String, knownSize: Long): List<PageRef>? = runCatching {
        val cached = cacheZip(context, uri, knownSize)
        ZipFile(cached).use { zf ->
            zf.entries().toList()
                .filter { !it.isDirectory && isImage(it.name) }
                .map { it.name }
                .sortedWith(naturalOrder)
                .map { PageRef(it, it.substringAfterLast('/'), uri) }
        }
    }.getOrNull()

    private fun collectImages(dir: DocumentFile, depth: Int): List<DocumentFile> {
        if (depth < 0) return emptyList()
        val children = runCatching { dir.listFiles().toList() }.getOrDefault(emptyList())
        val imgs = children.filter { !it.isDirectory && isImage(it.name.orEmpty()) }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
        if (imgs.isNotEmpty()) return imgs
        // 只有一层子目录时继续往里找
        return children.filter { it.isDirectory }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
            .flatMap { collectImages(it, depth - 1) }
    }

    private fun pdfPageCount(context: Context, uri: String): Int = runCatching {
        context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { fd ->
            PdfRenderer(fd).use { it.pageCount }
        } ?: 0
    }.getOrDefault(0)

    /** content:// 的压缩包复制到私有缓存，才能用 ZipFile 随机访问 */
    fun cacheZip(context: Context, comic: Comic): File =
        cacheZip(context, comic.uri, comic.sizeBytes)

    /** 只算出副本路径，不复制 —— 封面先判断「副本在不在」再决定要不要真去拷 */
    fun zipCacheFile(context: Context, uri: String): File =
        File(File(context.cacheDir, "cbz").apply { mkdirs() }, md5(uri) + ".zip")

    /** 同上，用于「文件夹里的 cbz」这种没有 Comic 对象的场景 */
    fun cacheZip(context: Context, uri: String, knownSize: Long): File {
        val dir = File(context.cacheDir, "cbz").apply { mkdirs() }
        val file = File(dir, md5(uri) + ".zip")
        if (file.exists() && file.length() > 0 && (knownSize <= 0 || file.length() == knownSize)) {
            return file
        }
        val tmp = File(dir, file.name + ".tmp")
        context.contentResolver.openInputStream(Uri.parse(uri))?.use { ins ->
            tmp.outputStream().use { out -> ins.copyTo(out, 64 * 1024) }
        } ?: return file
        if (tmp.length() > 0) {
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }
        return file
    }

    // ---------------- 封面 ----------------

    /**
     * 书架封面（快速路径）：只碰「第一张图」，不为一本漫画建整份清单。
     *
     * 旧做法是 `docOf()` 把每一话的每一张图都列一遍，再读第一页 —— 一本几十话的漫画
     * 要跑几十次目录查询，封面自然慢。这里改成：文件夹只看前几层、只取最靠前的几张图；
     * 压缩包优先用阅读时已经复制好的副本，没有就流式读到第一个图片条目为止，
     * 不再为了封面把整个 cbz 拷一遍。
     */
    suspend fun quickCover(context: Context, comic: Comic, maxWidth: Int = 360): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                when (ComicType.of(comic.type)) {
                    ComicType.FOLDER -> folderCoverFast(context, comic.uri, maxWidth)
                    ComicType.IMAGES -> imagesCoverFast(context, comic.uri, maxWidth)
                    ComicType.ZIP -> zipCoverFast(context, comic.uri, comic.sizeBytes, maxWidth)
                    ComicType.MULTI -> comic.uri.split('\n')
                        .firstOrNull { it.isNotBlank() }
                        ?.let { zipCoverFast(context, it, 0L, maxWidth) }
                    ComicType.PDF -> pdfCoverFast(context, comic.uri, maxWidth)
                }
            }.getOrNull()
        }

    /** 文件夹：根目录散图优先，否则按自然顺序进前几个话目录取最靠前的图 */
    private fun folderCoverFast(context: Context, treeUri: String, maxWidth: Int): Bitmap? {
        val root = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) }.getOrNull()
            ?: return null
        val children = runCatching { root.listFiles().toList() }.getOrDefault(emptyList())

        val picks = ArrayList<DocumentFile>()
        children.filter { !it.isDirectory && isImage(it.name.orEmpty()) }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
            .take(2)
            .let { picks.addAll(it) }
        if (picks.isEmpty()) {
            for (dir in children.filter { it.isDirectory }
                .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
                .take(3)) {
                firstImages(dir, 2, 3, picks)
                if (picks.isNotEmpty()) break
            }
        }
        for (f in picks) {
            val bmp = runCatching {
                context.contentResolver.openInputStream(f.uri)?.use { decodeSampled(it, maxWidth) }
            }.getOrNull()
            if (bmp != null) return bmp
        }
        return null
    }

    /** 目录里最靠前的几张图：找到就停，只往下钻 [depth] 层 */
    private fun firstImages(dir: DocumentFile, depth: Int, want: Int, out: MutableList<DocumentFile>) {
        if (depth < 0 || out.size >= want) return
        val children = runCatching { dir.listFiles().toList() }.getOrDefault(emptyList())
        val imgs = children.filter { !it.isDirectory && isImage(it.name.orEmpty()) }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })
        if (imgs.isNotEmpty()) {
            out.addAll(imgs.take(want - out.size))
            return
        }
        for (sub in children.filter { it.isDirectory }
            .sortedWith(compareBy(naturalOrder) { it.name ?: "" })) {
            firstImages(sub, depth - 1, want, out)
            if (out.size >= want) return
        }
    }

    /** 多选图片导入的书：按文件名取最前面的图 */
    private fun imagesCoverFast(context: Context, uris: String, maxWidth: Int): Bitmap? {
        val list = uris.split('\n').filter { it.isNotBlank() }
            .sortedWith(compareBy(naturalOrder) { it.substringAfterLast('/') })
            .take(3)
        for (u in list) {
            val bmp = runCatching {
                context.contentResolver.openInputStream(Uri.parse(u))?.use { decodeSampled(it, maxWidth) }
            }.getOrNull()
            if (bmp != null) return bmp
        }
        return null
    }

    /** cbz / zip：有副本就按条目名取第一页；没有副本就流式读第一个图片条目 */
    private fun zipCoverFast(context: Context, uri: String, knownSize: Long, maxWidth: Int): Bitmap? {
        val cached = zipCacheFile(context, uri)
        if (cached.exists() && cached.length() > 0) {
            val hit = runCatching {
                ZipFile(cached).use { zf ->
                    val firstName = zf.entries().toList()
                        .filter { !it.isDirectory && isImage(it.name) }
                        .map { it.name }
                        .sortedWith(naturalOrder)
                        .firstOrNull()
                    if (firstName == null) null
                    else zf.getInputStream(zf.getEntry(firstName))?.use { decodeSampled(it, maxWidth) }
                }
            }.getOrNull()
            if (hit != null) return hit
        }
        val bytes = streamFirstImage(context, uri) ?: return null
        return decodeSampled(bytes, maxWidth)
    }

    /** 顺序读压缩包，读到第一个图片条目就停（不解压/复制其余内容） */
    private fun streamFirstImage(context: Context, uri: String): ByteArray? = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uri))?.use { raw ->
            ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zis ->
                var entry = zis.nextEntry
                var guard = 0
                while (entry != null && guard++ < 800) {
                    if (!entry.isDirectory && isImage(entry.name)) return@use zis.readBytes()
                    entry = zis.nextEntry
                }
                null
            }
        }
    }.getOrNull()

    private fun pdfCoverFast(context: Context, uri: String, maxWidth: Int): Bitmap? {
        val fd = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: return null
        val bmp = runCatching { PdfRenderer(fd).use { renderPdfFirstPage(it, maxWidth) } }.getOrNull()
        runCatching { fd.close() }
        return bmp
    }

    /** 取第一页缩略图；失败返回 null，界面用默认封面兜底 */
    suspend fun cover(context: Context, comic: Comic, maxWidth: Int = 360): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                when (ComicType.of(comic.type)) {
                    ComicType.ZIP -> {
                        val file = cacheZip(context, comic)
                        ZipFile(file).use { zf ->
                            val doc = zipDoc(zf)
                            val first = doc.pages.firstOrNull() ?: return@runCatching null
                            zf.getInputStream(zf.getEntry(first.key))?.use { decodeSampled(it, maxWidth) }
                        }
                    }

                    ComicType.FOLDER, ComicType.IMAGES, ComicType.MULTI -> {
                        val doc = docOf(context, comic)
                        val first = doc.pages.firstOrNull() ?: return@runCatching null
                        if (first.zipUri.isNotEmpty()) {
                            val cached = cacheZip(context, first.zipUri, 0L)
                            ZipFile(cached).use { zf ->
                                val entry = zf.getEntry(first.key)
                                zf.getInputStream(entry)?.use { decodeSampled(it, maxWidth) }
                            }
                        } else {
                            context.contentResolver.openInputStream(Uri.parse(first.key))
                                ?.use { decodeSampled(it, maxWidth) }
                        }
                    }

                    ComicType.PDF -> {
                        val fd = context.contentResolver.openFileDescriptor(
                            Uri.parse(comic.uri), "r"
                        ) ?: return@runCatching null
                        val bmp = runCatching {
                            PdfRenderer(fd).use { renderPdfFirstPage(it, maxWidth) }
                        }.getOrNull()
                        runCatching { fd.close() }
                        bmp
                    }
                }
            }.getOrNull()
        }

    private fun renderPdfFirstPage(renderer: PdfRenderer, maxWidth: Int): Bitmap? {
        if (renderer.pageCount <= 0) return null
        val page = renderer.openPage(0)
        return try {
            val scale = maxWidth.toFloat() / page.width
            val bmp = Bitmap.createBitmap(
                maxWidth,
                (page.height * scale).toInt().coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            bmp.eraseColor(android.graphics.Color.WHITE)
            page.render(
                bmp, null,
                android.graphics.Matrix().apply { setScale(scale, scale) },
                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
            )
            bmp
        } finally {
            page.close()
        }
    }

    fun decodeSampled(stream: InputStream, targetWidth: Int): Bitmap? =
        runCatching { decodeSampled(stream.readBytes(), targetWidth) }.getOrNull()

    fun decodeSampled(bytes: ByteArray, targetWidth: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull()
    }

    fun md5(s: String): String {
        val d = java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }
}
