package com.localcomic.app

import com.localcomic.app.comic.ComicSource
import com.localcomic.app.comic.ComicType
import com.localcomic.app.comic.PageRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ComicSourceTest {

    // ---------------- 自然排序 ----------------

    @Test
    fun natural_order_puts_2_before_10() {
        val names = listOf("10.jpg", "2.jpg", "1.jpg", "3.jpg")
        val sorted = names.sortedWith(ComicSource.naturalOrder)
        assertEquals(listOf("1.jpg", "2.jpg", "3.jpg", "10.jpg"), sorted)
    }

    @Test
    fun natural_order_handles_chinese_chapter_names() {
        val names = listOf("第10话", "第2话", "第1话")
        val sorted = names.sortedWith(ComicSource.naturalOrder)
        assertEquals(listOf("第1话", "第2话", "第10话"), sorted)
    }

    @Test
    fun natural_order_is_case_insensitive() {
        assertTrue(ComicSource.compareNatural("A.jpg", "a.jpg") == 0)
        val sorted = listOf("b.jpg", "A.jpg").sortedWith(ComicSource.naturalOrder)
        assertEquals(listOf("A.jpg", "b.jpg"), sorted)
    }

    // ---------------- 章节切分 ----------------

    @Test
    fun zip_folders_become_chapters() {
        val entries = listOf(
            "第1话/01.jpg", "第1话/02.jpg",
            "第2话/01.jpg", "第2话/02.jpg", "第2话/03.jpg"
        )
        val chs = ComicSource.groupChapters(entries)
        assertEquals(2, chs.size)
        assertEquals("第1话", chs[0].title)
        assertEquals(0, chs[0].start)
        assertEquals(2, chs[0].count)
        assertEquals("第2话", chs[1].title)
        assertEquals(2, chs[1].start)
        assertEquals(3, chs[1].count)
        assertEquals(5, chs[1].end)
    }

    @Test
    fun single_folder_is_one_chapter() {
        val chs = ComicSource.groupChapters(listOf("ch1/a.jpg", "ch1/b.jpg"))
        assertEquals(1, chs.size)
        assertEquals("ch1", chs[0].title)
        assertEquals(2, chs[0].count)
    }

    @Test
    fun flat_zip_is_one_chapter() {
        val chs = ComicSource.groupChapters(listOf("001.jpg", "002.jpg", "003.jpg"))
        assertEquals(1, chs.size)
        assertEquals("全一话", chs[0].title)
        assertEquals(3, chs[0].count)
    }

    // ---------------- 压缩包解析 ----------------

    @Test
    fun zip_doc_sorts_pages_and_skips_junk() {
        val file = File.createTempFile("comic", ".zip")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { zos ->
            fun put(name: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
            put("第1话/10.jpg")
            put("第1话/2.jpg")
            put("第2话/1.png")
            put("ComicInfo.xml")
            put("cover.jpg")
        }

        val zf = java.util.zip.ZipFile(file)
        val doc = try {
            ComicSource.zipDoc(zf)
        } finally {
            zf.close()
        }

        assertEquals(ComicType.ZIP, doc.type)
        // cover.jpg 没有目录，会被算进第一话之前，但仍然是有效图片页
        val names = doc.pages.map { it.name }
        assertTrue(names.contains("2.jpg"))
        assertFalse(names.contains("ComicInfo.xml"))
        assertEquals(4, doc.pageCount)

        val chs = doc.chapters
        assertTrue("第1话 的两页要排在一起", chs.any { it.count == 2 })
        val body = doc.pages.map { it.key }
        assertTrue(body.indexOf("第1话/2.jpg") < body.indexOf("第1话/10.jpg"))
    }

    // ---------------- 文件夹＝一本多话（图片目录 + 压缩包） ----------------

    @Test
    fun folder_doc_orders_mixed_chapters_naturally() {
        val direct = emptyList<PageRef>()
        val chs = listOf(
            "第2话" to listOf(PageRef("第2话/1.jpg", "1.jpg", "content://x.cbz")),
            "第10话" to listOf(PageRef("第10话/1.jpg", "1.jpg", "content://x.cbz")),
            "第1话" to listOf(PageRef("第1话/1.jpg", "1.jpg"))
        )
        val doc = ComicSource.buildFolderDoc(direct, chs)
        assertEquals(listOf("第1话", "第2话", "第10话"), doc.chapters.map { it.title })
        assertEquals(listOf(0, 1, 2), doc.chapters.map { it.start })
        assertEquals(3, doc.pageCount)
        // 来自 cbz 的页要记住是哪个压缩包
        assertEquals("content://x.cbz", doc.pages[1].zipUri)
        assertEquals("", doc.pages[0].zipUri)
    }

    @Test
    fun folder_doc_puts_loose_images_first() {
        val direct = listOf(PageRef("content://a.jpg", "a.jpg"))
        val doc = ComicSource.buildFolderDoc(
            direct,
            listOf("第1话" to listOf(PageRef("第1话/1.jpg", "1.jpg")))
        )
        assertEquals(2, doc.chapters.size)
        assertEquals(0, doc.chapters[0].start)
        assertEquals(1, doc.chapters[0].count)
        assertEquals(1, doc.chapters[1].start)
        assertEquals("第1话", doc.chapters[1].title)
        assertEquals(2, doc.pageCount)
    }

    @Test
    fun folder_doc_with_nothing_is_empty() {
        val doc = ComicSource.buildFolderDoc(emptyList(), emptyList())
        assertEquals(0, doc.pageCount)
        assertTrue(doc.chapters.isEmpty())
    }

    // ---------------- 同一话既是图片目录又是 cbz ----------------

    @Test
    fun same_chapter_image_dir_and_cbz_become_one_chapter() {
        // 用户的目录：漫画/第一话的图片 + 漫画/第一话.cbz —— 只有一话
        val folder = "第一话的图片" to listOf(
            PageRef("content://dir/1.jpg", "1.jpg"),
            PageRef("content://dir/2.jpg", "2.jpg"),
            PageRef("content://dir/3.jpg", "3.jpg")
        )
        val cbz = "第一话.cbz" to listOf(
            PageRef("1.jpg", "1.jpg", "content://z.cbz"),
            PageRef("2.jpg", "2.jpg", "content://z.cbz"),
            PageRef("3.jpg", "3.jpg", "content://z.cbz")
        )
        val doc = ComicSource.buildFolderDoc(emptyList(), listOf(folder, cbz))
        assertEquals(1, doc.chapters.size)
        assertEquals(3, doc.pageCount)
        // 显示名挑干净的那个，不要「的图片」
        assertEquals("第一话", doc.chapters[0].title)
    }

    @Test
    fun dedupe_keeps_the_bigger_copy() {
        val folder = "第1话的图片" to listOf(PageRef("content://dir/1.jpg", "1.jpg"))
        val cbz = "第1话.cbz" to (1..20).map {
            PageRef("$it.jpg", "$it.jpg", "content://z.cbz")
        }
        val doc = ComicSource.buildFolderDoc(emptyList(), listOf(folder, cbz))
        assertEquals(1, doc.chapters.size)
        assertEquals(20, doc.pageCount)
        assertEquals("content://z.cbz", doc.pages[0].zipUri)
    }

    @Test
    fun two_different_chapters_are_not_merged() {
        val a = "第1话" to listOf(PageRef("content://a/1.jpg", "1.jpg"))
        val b = "第2话.cbz" to listOf(PageRef("1.jpg", "1.jpg", "content://b.cbz"))
        val doc = ComicSource.buildFolderDoc(emptyList(), listOf(a, b))
        assertEquals(2, doc.chapters.size)
        assertEquals(2, doc.pageCount)
    }

    @Test
    fun upper_lower_halves_of_one_chapter_are_not_merged() {
        val up = "第1话上" to listOf(PageRef("content://a/1.jpg", "1.jpg"))
        val down = "第1话下.cbz" to listOf(PageRef("1.jpg", "1.jpg", "content://b.cbz"))
        assertEquals(2, ComicSource.buildFolderDoc(emptyList(), listOf(up, down)).chapters.size)
    }

    @Test
    fun series_name_prefix_counts_as_same_chapter() {
        assertEquals(true, ComicSource.sameChapter("斗破苍穹 第1话.cbz", "第1话"))
        // 但「第1话-第2话合集」多出来的是另一话，不能合并
        assertEquals(false, ComicSource.sameChapter("第1话-第2话合集.cbz", "第1话"))
    }

    @Test
    fun chapter_key_ignores_noise_words_and_spacing() {
        assertEquals(ComicSource.chapterKey("第1话"), ComicSource.chapterKey("第 1 话的图片"))
        assertEquals(ComicSource.chapterKey("ch01"), ComicSource.chapterKey("CH01.png"))
        assertTrue(ComicSource.chapterKey("第１０话") == ComicSource.chapterKey("第10话"))
    }

    // ---------------- 旧条目回收（uri 路径判断） ----------------

    @Test
    fun uri_inside_checks_tree_and_document_uris() {
        val root = "content://com.android.externalstorage.documents/tree/primary%3Acomic%2F%E6%BC%AB%E7%94%BB"
        val childCbz = "content://com.android.externalstorage.documents/document/primary%3Acomic%2F%E6%BC%AB%E7%94%BB%2F%E7%AC%AC%E4%B8%80%E8%AF%9D.cbz"
        val childDir = "content://com.android.externalstorage.documents/tree/primary%3Acomic%2F%E6%BC%AB%E7%94%BB/document/primary%3Acomic%2F%E6%BC%AB%E7%94%BB%2F%E7%AC%AC%E4%B8%80%E8%AF%9D%E7%9A%84%E5%9B%BE%E7%89%87"
        val sibling = "content://com.android.externalstorage.documents/tree/primary%3Acomic%2F%E7%81%AB%E5%BD%B1"
        assertTrue(ComicSource.isInside(childCbz, root))
        assertTrue(ComicSource.isInside(childDir, root))
        assertTrue(!ComicSource.isInside(sibling, root))
        assertTrue(!ComicSource.isInside(root, root))
    }

    @Test
    fun zip_and_folder_with_same_length_and_related_names_merge() {
        // 用户的情况：cbz 是「白衣剑仙 第一章」，图片放在 白衣剑仙/第01話/ 里，名字对不齐
        val folder = "白衣剑仙" to (1..30).map { PageRef("content://d/$it.jpg", "$it.jpg") }
        val cbz = "白衣剑仙 第一章" to (1..30).map {
            PageRef("$it.jpg", "$it.jpg", "content://z.cbz")
        }
        val doc = ComicSource.buildFolderDoc(emptyList(), listOf(folder, cbz))
        assertEquals(1, doc.chapters.size)
        assertEquals(30, doc.pageCount)
    }

    @Test
    fun two_zip_chapters_with_same_length_stay_separate() {
        // 都是压缩包时不能靠页数猜，页数刚好相同的两话必须都留着
        val a = "第1话" to (1..20).map { PageRef("$it.jpg", "$it.jpg", "content://a.cbz") }
        val b = "第2话" to (1..20).map { PageRef("$it.jpg", "$it.jpg", "content://b.cbz") }
        assertEquals(2, ComicSource.buildFolderDoc(emptyList(), listOf(a, b)).chapters.size)
    }

    @Test
    fun folder_chapters_with_same_length_stay_separate() {
        val a = "第1话的图片" to (1..20).map { PageRef("content://a/$it.jpg", "$it.jpg") }
        val b = "第2话的图片" to (1..20).map { PageRef("content://b/$it.jpg", "$it.jpg") }
        assertEquals(2, ComicSource.buildFolderDoc(emptyList(), listOf(a, b)).chapters.size)
    }

    // ---------------- 系列名（书名）识别 ----------------

    @Test
    fun series_key_keeps_the_book_name() {
        assertEquals("最棒的她们", ComicSource.seriesPrefix("最棒的她们 第01話.cbz"))
        assertEquals(
            ComicSource.seriesKey("最棒的她们 第01話.cbz"),
            ComicSource.seriesKey("最棒的她们 第2话.zip")
        )
        assertEquals("火影", ComicSource.seriesPrefix("火影02.cbz"))
        assertEquals("5等分的新娘", ComicSource.seriesPrefix("5等分的新娘 第01话.cbz"))
        assertEquals("20世纪少年", ComicSource.seriesPrefix("20世纪少年 第01话.cbz"))
        assertEquals("One Piece", ComicSource.seriesPrefix("One Piece 1000.cbz"))
    }

    @Test
    fun series_key_is_blank_without_a_chapter_number() {
        assertEquals("", ComicSource.seriesPrefix("第01話.cbz"))
        assertEquals("", ComicSource.seriesKey("第一本.cbz"))
        assertEquals("", ComicSource.seriesKey("海贼王.cbz"))
        assertEquals("", ComicSource.seriesKey("1984.cbz"))
    }

    @Test
    fun chapter_title_drops_the_series_name() {
        assertEquals("第01話", ComicSource.chapterTitleOf("最棒的她们 第01話.cbz"))
        assertEquals("第2话", ComicSource.chapterTitleOf("斗破苍穹 第2话.cbz"))
        assertEquals("第1话的图片", ComicSource.chapterTitleOf("第1话的图片"))
    }

    // ---------------- 类型识别 ----------------

    @Test
    fun type_by_file_name() {
        assertEquals(ComicType.ZIP, ComicType.ofFileName("a.CBZ"))
        assertEquals(ComicType.ZIP, ComicType.ofFileName("a.zip"))
        assertEquals(ComicType.PDF, ComicType.ofFileName("a.PDF"))
        assertEquals(ComicType.IMAGES, ComicType.ofFileName("a.WEBP"))
        assertEquals(null, ComicType.ofFileName("a.txt"))
    }

    @Test
    fun image_extensions() {
        assertTrue(ComicSource.isImage("001.JPG"))
        assertTrue(ComicSource.isImage("p.png"))
        assertFalse(ComicSource.isImage("info.xml"))
    }
}
