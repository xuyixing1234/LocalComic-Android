package com.localcomic.app.comic

/**
 * 扫描用的只读节点。真实实现是 SAF 的 DocumentFile，单元测试用内存树。
 * 抽出来是为了让「哪些目录算一本书」这套规则可以脱离 Android 直接测。
 */
interface ScanNode {
    val nodeName: String?
    val nodeIsDir: Boolean
    val nodeId: String
    val nodeSize: Long
    val nodeModified: Long
    fun nodeChildren(): List<ScanNode>
}

/**
 * 扫到的一本书：节点 + 类型（zip / pdf / folder / multi）+ 所在文件夹名。
 *
 * [parts] 只在 type = multi 时有值：同一系列的多个 cbz 合成的一本，按章节顺序排列；
 * [parent] 是这些文件所在目录的 nodeId，用来回收旧的重复条目。
 */
data class ScanHit(
    val node: ScanNode,
    val type: String,
    val folder: String,
    val parts: List<ScanNode> = emptyList(),
    val parent: String = ""
)

/**
 * 文件夹扫描规则（每一层都适用）：
 * 1. 压缩包（cbz/zip）与 PDF 出现在哪一层就各算一本 —— 先收本层文件，再继续往里走；
 * 2. 本层没有装东西的子目录时：有散图就把整个目录算一本（已经收过 cbz/pdf 的目录不再算）；
 * 3. 子目录里只要有内容（图片 / cbz / pdf）就一定继续往下钻，
 *    不会因为「只有一个子目录」「名字不像章节」被跳过；
 * 4. 多个子目录都直接装图、且名字像「第1话 / 01 / ch01」→ 外层算一本多话；
 * 5. 本层同时有 cbz 和装图的子目录、名字都像章节 → 这是同一本漫画把几话拆成了目录/压缩包，
 *    整层算一本，不再一本书变两本；只有一个 cbz + 一个图片目录时，只要目录里还有
 *    「第01話」这种章节子目录，也算同一本。
 * 6. 名字带着同一个系列名、后面跟着话号的多个 cbz（`最棒的她们 第01話.cbz` … `第08話.cbz`）
 *    是同一本的不同话，合成一本（type = multi），不再「一本变八本」；
 *    同理，一系列「最棒的她们 第01話/」这样的图片子目录也算同一本。
 */
object Scanner {

    private const val MAX_DEPTH = 10
    private const val LOOK_DEPTH = 4

    fun scan(
        root: ScanNode,
        rootName: String = "存储文件夹",
        onProgress: (Int) -> Unit = {}
    ): List<ScanHit> {
        val out = ArrayList<ScanHit>()
        walk(root, rootName, 0, out, onProgress)
        return out
    }

    private fun walk(
        dir: ScanNode,
        rootName: String,
        depth: Int,
        out: MutableList<ScanHit>,
        onProgress: (Int) -> Unit
    ) {
        if (depth > MAX_DEPTH) return
        val children = dir.nodeChildren()
        val files = children.filter { !it.nodeIsDir }
        val dirs = children.filter { it.nodeIsDir }
            .sortedWith(compareBy(ComicSource.naturalOrder) { it.nodeName ?: "" })

        val group = dir.nodeName ?: rootName

        val zipFiles = files.filter { ComicSource.isZipName(it.nodeName.orEmpty()) }
        val pdfFiles = files.filter { ComicSource.isPdfName(it.nodeName.orEmpty()) }
        val withContent = dirs.filter { hasContent(it, LOOK_DEPTH) }
        val imageDirs = withContent.filter { hasImages(it, LOOK_DEPTH) }

        // 0) 同一本漫画既有图片目录又有 cbz：整层算一本（章节在阅读器里合并）
        if (pdfFiles.isEmpty() && zipFiles.isNotEmpty() && imageDirs.isNotEmpty() &&
            mixedIsOneBook(zipFiles, imageDirs)
        ) {
            out.add(ScanHit(dir, "folder", group))
            return
        }

        // 0.5) 本层子目录全是同一系列的「第N话」→ 整层一本，书名用系列名
        //      （`漫画/最棒的她们 第01話/` … `第08話/` 这种不再按目录各算一本）
        val dirSeries = sharedSeries(withContent)
        if (dirSeries != null &&
            pdfFiles.isEmpty() &&
            zipFiles.all { it.nodeName?.let { n -> ComicSource.seriesKey(n) == dirSeries.key } == true }
        ) {
            out.add(ScanHit(NamedNode(dir, dirSeries.title), "folder", group))
            return
        }

        // 1) 本层的 cbz / zip / pdf：同一系列名的话号文件合成一本，其余各算一本
        val multiBooks = multiBooksOf(dir, rootName, zipFiles, pdfFiles, withContent)
        val groupedIds = multiBooks.flatMap { it.second }.map { it.nodeId }.toSet()

        files.forEach { f ->
            val name = f.nodeName ?: return@forEach
            if (f.nodeId in groupedIds) return@forEach
            when {
                ComicSource.isZipName(name) -> out.add(ScanHit(f, "zip", group))
                ComicSource.isPdfName(name) -> out.add(ScanHit(f, "pdf", group))
            }
        }
        if (out.size % 4 == 0) onProgress(out.size)

        multiBooks.forEach { (title, parts) ->
            val key = ComicSource.seriesKey(parts.firstOrNull()?.nodeName.orEmpty()).ifBlank { "all" }
            out.add(
                ScanHit(
                    node = GroupNode(dir, title, key, parts),
                    type = "multi",
                    folder = group,
                    parts = parts,
                    parent = dir.nodeId
                )
            )
        }

        // 2) 到底了：本层有散图就是一本
        if (withContent.isEmpty()) {
            val ownImages = files.any { ComicSource.isImage(it.nodeName.orEmpty()) }
            val ownBooks = files.any {
                val n = it.nodeName.orEmpty()
                ComicSource.isZipName(n) || ComicSource.isPdfName(n)
            }
            if (ownImages && !ownBooks) out.add(ScanHit(dir, "folder", group))
            return
        }

        // 4) 子目录是这一本的若干话（`第01話/` `01/` `ch01/` `最棒的她们 第01話/`）→ 这一层就是一本书
        //    按「一个文件夹＝一部漫画」：到这里就不该再往下切成多本了，
        //    图片是直接放在话目录里、还是又套了一层（话目录/高清/…），都不影响判断。
        //    本层已经合成过一本（multi）时不再整层算一本，否则同一批 cbz 会被算两遍。
        if (multiBooks.isEmpty() && looksLikeChapters(withContent)) {
            out.add(ScanHit(dir, "folder", group))
            return
        }

        // 3) 其余一律往下钻
        withContent.forEach { walk(it, group, depth + 1, out, onProgress) }
    }

    /**
     * 本层需要合成一本的 cbz 组合：类型名 + 组成文件（按自然顺序）。
     *
     * 两种情况：
     * - 名字带同一个系列名（`最棒的她们 第01話.cbz` / `第02話.cbz`）；
     * - 这一层只有纯话号命名的 cbz（`01.cbz` / `02.cbz`），且没有别的东西 —— 那就是一本。
     */
    private fun multiBooksOf(
        dir: ScanNode,
        rootName: String,
        zipFiles: List<ScanNode>,
        pdfFiles: List<ScanNode>,
        withContent: List<ScanNode>
    ): List<Pair<String, List<ScanNode>>> {
        if (zipFiles.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, List<ScanNode>>>()

        zipFiles.groupBy { it.nodeName?.let { n -> ComicSource.seriesKey(n) }.orEmpty() }
            .filter { (key, list) -> key.isNotBlank() && list.size >= 2 }
            .forEach { (_, list) ->
                val ordered = list.sortedWith(compareBy(ComicSource.naturalOrder) { it.nodeName ?: "" })
                val title = seriesTitle(ordered.first().nodeName.orEmpty())
                out.add(title.ifBlank { dir.nodeName ?: rootName } to ordered)
            }

        // 纯话号：01.cbz / 02.cbz … 且这一层没有目录、没有 pdf、每个名字都像话号
        if (out.isEmpty() && pdfFiles.isEmpty() && withContent.isEmpty() && zipFiles.size >= 2 &&
            zipFiles.all { chapterLike(it.nodeName.orEmpty()) }
        ) {
            val ordered = zipFiles.sortedWith(compareBy(ComicSource.naturalOrder) { it.nodeName ?: "" })
            out.add((dir.nodeName ?: rootName) to ordered)
        }
        return out
    }

    /** 一组名字里共同的系列名：全部带同一个非空系列名时返回（key + 显示名），否则 null */
    private fun sharedSeries(nodes: List<ScanNode>): Series? {
        if (nodes.size < 2) return null
        val keys = nodes.map { ComicSource.seriesKey(it.nodeName.orEmpty()) }
        if (keys.any { it.isBlank() }) return null
        val key = keys.first()
        if (keys.any { it != key }) return null
        val title = seriesTitle(nodes.first().nodeName.orEmpty()).ifBlank { key }
        return Series(key, title)
    }

    /** 系列名显示用：`最棒的她们 第01話` → `最棒的她们` */
    private fun seriesTitle(name: String): String = ComicSource.seriesPrefix(name)

    private data class Series(val key: String, val title: String)

    /** 只换显示名、id 仍指向原目录的节点（书名要叫 `最棒的她们`，而不是外层文件夹名） */
    private class NamedNode(private val base: ScanNode, private val alias: String) : ScanNode {
        override val nodeName: String get() = alias
        override val nodeIsDir: Boolean get() = true
        override val nodeId: String get() = base.nodeId
        override val nodeSize: Long get() = base.nodeSize
        override val nodeModified: Long get() = base.nodeModified
        override fun nodeChildren(): List<ScanNode> = base.nodeChildren()
    }

    /** 合成一本的虚拟节点：id 由「目录 + 系列名」得出，重复扫描保持稳定 */
    private class GroupNode(
        private val base: ScanNode,
        private val title: String,
        private val key: String,
        private val parts: List<ScanNode>
    ) : ScanNode {
        override val nodeName: String get() = title
        override val nodeIsDir: Boolean get() = true
        override val nodeId: String get() = "${base.nodeId}#$key"
        override val nodeSize: Long get() = parts.fold(0L) { acc, n -> acc + n.nodeSize }
        override val nodeModified: Long get() = parts.maxOfOrNull { it.nodeModified } ?: 0L
        override fun nodeChildren(): List<ScanNode> = parts
    }

    /** 目录里（含几层子目录）有没有漫画内容：图片、cbz/zip、pdf 任一即可 */
    private fun hasContent(dir: ScanNode, depth: Int): Boolean {
        if (depth < 0) return false
        val children = dir.nodeChildren()
        if (children.any { !it.nodeIsDir && isComicFile(it.nodeName.orEmpty()) }) return true
        return children.any { it.nodeIsDir && hasContent(it, depth - 1) }
    }

    /** 目录里（含几层子目录）有没有图片 —— 只有它才会被当成「一本图片漫画」 */
    private fun hasImages(dir: ScanNode, depth: Int): Boolean {
        if (depth < 0) return false
        val children = dir.nodeChildren()
        if (children.any { !it.nodeIsDir && ComicSource.isImage(it.nodeName.orEmpty()) }) return true
        return children.any { it.nodeIsDir && hasImages(it, depth - 1) }
    }

    private fun isComicFile(name: String): Boolean =
        ComicSource.isImage(name) || ComicSource.isZipName(name) || ComicSource.isPdfName(name)

    private val chapterName = Regex(
        "^第?\\s*[0-9０-９零〇一二三四五六七八九十百千]+\\s*[话話章卷集部篇节節]|" +
            "(?i)^(ch|chap|chapter|ep|episode|vol)[\\s._-]*\\d+|^\\d{1,4}([\\s._-].*)?$"
    )

    private fun chapterLike(name: String): Boolean =
        name.isNotBlank() && chapterName.containsMatchIn(name.trim())

    private fun baseName(fileName: String): String =
        fileName.substringBeforeLast('.', fileName).trim()

    /** 目录下面有没有「第X话 / 01 / ch01」这种子目录 */
    private fun hasChapterChild(dir: ScanNode): Boolean =
        dir.nodeChildren().any { it.nodeIsDir && chapterLike(it.nodeName.orEmpty()) }

    /**
     * 这些子目录是不是「同一本书的若干话」：
     * - 全部带同一个系列名（`最棒的她们 第01話`、`最棒的她们 第02話`）；
     * - 名字大多是「第N话 / ch01 / vol.1」这种明确的话号；
     * - 名字大多是纯数字（`01` `02`），但要装了两话以上才算 —— `2024/` 这种单个数字目录可能是年份。
     *
     * 只要名字对得上就认，不管图片是直接放在话目录里还是又套了一层 —— 名字是不会骗人的。
     */
    private fun looksLikeChapters(dirs: List<ScanNode>): Boolean {
        if (dirs.isEmpty()) return false
        val names = dirs.map { it.nodeName.orEmpty() }
        val keys = names.map { ComicSource.seriesKey(it) }
        if (keys.none { it.isBlank() } && keys.distinct().size == 1) return true
        val strong = names.count { strongChapterName.containsMatchIn(it.trim()) }
        if (strong * 2 >= names.size) return true
        if (dirs.size < 2) return false
        val weak = names.count { chapterLike(it) }
        return weak * 2 >= names.size
    }

    /** 明确的话号：`第01話` / `ch01` / `vol.1`（纯数字不算） */
    private val strongChapterName = Regex(
        "第\\s*[0-9０-９零〇一二三四五六七八九十百千万]+\\s*[话話章卷集部篇节節回]|" +
            "(?i)^(ch|chap|chapter|ep|episode|vol)\\s*[._-]?\\s*\\d+"
    )

    /**
     * 本层同时有 cbz 和装图的子目录时，判断是不是「一本书拆成多话」：
     * 全部名字都像章节；或者全部名字带同一个系列名（`最棒的她们 第01話.cbz` + `最棒的她们 第02話/`）；
     * 或者只有一个 cbz + 一个目录且名字对得上。
     * 名字都对不上时不合并，避免把「分类里两本不同的书」并成一本。
     */
    private fun mixedIsOneBook(zips: List<ScanNode>, dirs: List<ScanNode>): Boolean {
        val all = zips.map { baseName(it.nodeName.orEmpty()) } + dirs.map { it.nodeName.orEmpty() }
        if (all.all { chapterLike(it) }) return true
        val keys = all.map { ComicSource.seriesKey(it) }
        if (keys.none { it.isBlank() } && keys.distinct().size == 1) return true
        if (zips.size == 1 && dirs.size == 1) {
            val dirName = dirs[0].nodeName.orEmpty().trim()
            val zipBase = baseName(zips[0].nodeName.orEmpty())
            if (chapterLike(dirName) || chapterLike(zipBase)) return true
            if (dirName.isNotEmpty() && zipBase.isNotEmpty() &&
                (zipBase.contains(dirName, true) || dirName.contains(zipBase, true))
            ) {
                return true
            }
            // 图片放在「系列目录/第01話/」这种更深一层时，目录名本身不是章节名，
            // 但里面还有像章节的子目录 —— 说明它装的是同一部书的某一话，仍是同一本。
            if (hasChapterChild(dirs[0])) return true
        }
        return false
    }
}
