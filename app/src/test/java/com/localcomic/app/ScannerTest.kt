package com.localcomic.app

import com.localcomic.app.comic.ScanNode
import com.localcomic.app.comic.Scanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文件夹扫描的规则测试。
 * 用内存树模拟手机目录，覆盖「cbz 放在多层子目录里扫不到」这类真实问题。
 */
class ScannerTest {

    private class MemNode(
        override val nodeName: String,
        override val nodeIsDir: Boolean,
        private val kids: List<MemNode> = emptyList()
    ) : ScanNode {
        override val nodeId: String get() = "id:$nodeName:${kids.size}"
        override val nodeSize: Long get() = 0L
        override val nodeModified: Long get() = 0L
        override fun nodeChildren(): List<ScanNode> = kids
    }

    private fun dir(name: String, vararg kids: MemNode) = MemNode(name, true, kids.toList())
    private fun file(name: String) = MemNode(name, false)

    private fun scan(root: MemNode) = Scanner.scan(root).map { it.node.nodeName to it.type }

    // ---------------- cbz / zip ----------------

    @Test
    fun cbz_in_two_level_subfolder_is_found() {
        // 漫画文件夹 → 子文件夹 → 再进去一层才有 cbz；同系列的几话合成一本
        val root = dir(
            "漫画",
            dir("分类A", dir("火影", file("火影01.cbz"), file("火影02.cbz")))
        )
        val hits = scan(root)
        assertEquals(listOf("火影" to "multi"), hits)
    }

    @Test
    fun different_books_in_one_folder_stay_separate() {
        val root = dir(
            "漫画",
            dir("分类A", dir("书架", file("火影01.cbz"), file("海贼01.cbz"), file("死神.cbz")))
        )
        val hits = scan(root)
        assertEquals(3, hits.size)
        assertEquals(setOf("火影01.cbz", "海贼01.cbz", "死神.cbz"), hits.map { it.first }.toSet())
        assertTrue(hits.all { it.second == "zip" })
    }

    @Test
    fun cbz_in_three_level_subfolder_is_found() {
        val root = dir("/", dir("A", dir("B", dir("C", file("深.cbz")))))
        assertEquals(listOf<Pair<String, String>>("深.cbz" to "zip"), scan(root))
    }

    @Test
    fun cbz_at_root_and_in_subfolder_both_found() {
        val root = dir(
            "漫画",
            file("零散.cbz"),
            dir("合集", file("第一本.cbz"))
        )
        val names = scan(root).map { it.first }
        assertEquals(listOf("零散.cbz", "第一本.cbz"), names)
    }

    @Test
    fun pdf_in_deep_folder_is_found() {
        val root = dir("书", dir("扫描件", dir("2024", file("画集.pdf"))))
        assertEquals(listOf<Pair<String, String>>("画集.pdf" to "pdf"), scan(root))
    }

    // ---------------- 图片目录 ----------------

    @Test
    fun single_image_folder_is_one_book() {
        val root = dir("漫画", dir("单本", file("1.jpg"), file("2.jpg")))
        assertEquals(listOf<Pair<String, String>>("单本" to "folder"), scan(root))
    }

    @Test
    fun category_of_books_becomes_multiple_books() {
        val root = dir(
            "漫画",
            dir(
                "热血",
                dir("书一", file("1.jpg"), file("2.jpg")),
                dir("书二", file("1.jpg"))
            )
        )
        val hits = scan(root)
        assertEquals(2, hits.size)
        assertTrue(hits.all { it.second == "folder" })
        assertEquals(listOf("书一", "书二"), hits.map { it.first })
    }

    @Test
    fun chapter_folders_become_one_multi_chapter_book() {
        val root = dir(
            "漫画",
            dir(
                "海贼王",
                dir("第1话", file("1.jpg"), file("2.jpg")),
                dir("第2话", file("1.jpg"))
            )
        )
        assertEquals(listOf<Pair<String, String>>("海贼王" to "folder"), scan(root))
    }

    // ---------------- 混合 ----------------

    @Test
    fun cbz_next_to_cover_jpg_counts_only_once() {
        // 目录里既有 cbz 又有散图（比如封面.jpg），不应该多出一本「图片漫画」
        val root = dir("漫画", dir("书", file("封面.jpg"), file("全集.cbz")))
        assertEquals(listOf<Pair<String, String>>("全集.cbz" to "zip"), scan(root))
    }

    @Test
    fun image_book_and_cbz_sibling_in_same_folder() {
        val root = dir(
            "漫画",
            dir("图片本", file("1.jpg")),
            dir("压缩本", file("a.cbz"))
        )
        val hits = scan(root)
        assertEquals(2, hits.size)
        assertEquals(setOf("图片本" to "folder", "a.cbz" to "zip"), hits.toSet())
    }

    // ---------------- 图片目录 + cbz 混在同一本里 ----------------

    @Test
    fun image_chapter_dir_and_cbz_in_same_folder_is_one_book() {
        // 用户报的情况：漫画/第一章的图片 + 漫画/第二章.cbz，其实只有一本漫画
        val root = dir(
            "漫画",
            dir("第一章的图片", file("1.jpg"), file("2.jpg")),
            file("第二章.cbz")
        )
        val hits = scan(root)
        assertEquals(1, hits.size)
        assertEquals("漫画" to "folder", hits[0])
    }

    @Test
    fun cbz_named_after_series_merges_with_chapter_dir() {
        val root = dir(
            "斗破苍穹",
            dir("第1话", file("1.jpg")),
            file("斗破苍穹 第2话.cbz")
        )
        assertEquals(listOf<Pair<String, String>>("斗破苍穹" to "folder"), scan(root))
    }

    @Test
    fun several_cbz_plus_image_dir_all_chapter_like_is_one_book() {
        val root = dir(
            "书",
            dir("第1话", file("1.jpg")),
            file("第2话.cbz"),
            file("第3话.cbz")
        )
        assertEquals(listOf<Pair<String, String>>("书" to "folder"), scan(root))
    }

    @Test
    fun unrelated_cbz_and_image_folder_are_not_merged() {
        // 两本不同的漫画放在同一层：不能因为「一个 cbz + 一个图片目录」就并成一本
        val root = dir(
            "漫画",
            dir("海贼", file("1.jpg"), file("2.jpg")),
            file("火影.cbz")
        )
        val hits = scan(root)
        assertEquals(2, hits.size)
        assertEquals(setOf("海贼" to "folder", "火影.cbz" to "zip"), hits.toSet())
    }

    @Test
    fun pdf_is_not_merged_into_folder_book() {
        // PDF 还不能当「文件夹里的某一话」，保持各算一本，避免丢页
        val root = dir(
            "书",
            dir("第1话", file("1.jpg")),
            file("第2话.pdf")
        )
        val hits = scan(root)
        assertEquals(2, hits.size)
        assertEquals(setOf("书" to "folder", "第2话.pdf" to "pdf"), hits.toSet())
    }

    @Test
    fun merged_book_sits_in_its_own_parent_folder() {
        val root = dir(
            "漫画",
            dir(
                "分类A",
                dir("斗破", dir("第1话", file("1.jpg")), file("第2话.cbz"))
            )
        )
        assertEquals(listOf<Pair<String, String>>("斗破" to "folder"), scan(root))
    }

    @Test
    fun user_case_comic_folder_with_one_chapter_images_and_cbz() {
        // 用户的实际结构：comic/漫画/ 里既有第一话的图片，又有第一话.cbz —— 只有一本、一话
        val root = dir(
            "comic",
            dir(
                "漫画",
                dir("第一话的图片", file("1.jpg"), file("2.jpg")),
                file("第一话.cbz")
            )
        )
        val hits = scan(root)
        assertEquals(listOf<Pair<String, String>>("漫画" to "folder"), hits)
    }

    @Test
    fun chapter_dir_and_cbz_named_chapter_number_only() {
        // 1/ 和 1.cbz 这种纯数字命名也要认成一话
        val root = dir("漫画", dir("1", file("1.jpg")), file("1.cbz"))
        assertEquals(listOf<Pair<String, String>>("漫画" to "folder"), scan(root))
    }

    @Test
    fun cbz_beside_series_folder_with_chapter_subfolder_is_one_book() {
        // 用户截图：漫画/ 里既有 [鸽天尊] 白衣剑仙 第一章….cbz，又有 白衣剑仙/第01話/图片
        val root = dir(
            "漫画",
            file("[鸽天尊] 白衣剑仙 第一章 xxx.cbz"),
            dir("白衣剑仙", dir("第01話", file("1.jpg"), file("2.jpg")))
        )
        assertEquals(listOf<Pair<String, String>>("漫画" to "folder"), scan(root))
    }

    @Test
    fun empty_folder_scans_nothing() {
        val root = dir("空", dir("A"), dir("B", dir("C")))
        assertTrue(scan(root).isEmpty())
    }

    // ---------------- 同名系列被拆成好几本（用户截图的问题） ----------------

    /** 8 个 `最棒的她们 第NN話.cbz` 应该是一本、8 话 */
    @Test
    fun same_series_cbz_of_many_chapters_becomes_one_book() {
        val kids = (1..8).map { file("最棒的她们 第%02d話.cbz".format(it)) }
        val root = dir("漫画", dir("最棒的她们", *kids.toTypedArray()))
        val hits = Scanner.scan(root)
        assertEquals(1, hits.size)
        val hit = hits[0]
        assertEquals("multi", hit.type)
        assertEquals("最棒的她们", hit.node.nodeName)
        assertEquals(8, hit.parts.size)
        // 章节顺序按话号排好
        assertEquals("最棒的她们 第01話.cbz", hit.parts.first().nodeName)
        assertEquals("最棒的她们 第08話.cbz", hit.parts.last().nodeName)
    }

    /** 8 个 `最棒的她们 第NN話/` 图片目录也应该是一本、8 话 */
    @Test
    fun same_series_chapter_folders_become_one_book() {
        val kids = (1..8).map {
            dir("最棒的她们 第%02d話".format(it), file("1.jpg"), file("2.jpg"))
        }
        val root = dir("漫画", dir("最棒的她们", *kids.toTypedArray()))
        val hits = scan(root)
        assertEquals(listOf<Pair<String, String>>("最棒的她们" to "folder"), hits)
    }

    /** 同一层里两个系列混着放：各自合成一本，不能互相并 */
    @Test
    fun two_series_in_one_folder_make_two_books() {
        val root = dir(
            "漫画",
            dir(
                "合集",
                file("最棒的她们 第01話.cbz"),
                file("最棒的她们 第02話.cbz"),
                file("姐姐的诱惑 第01話.cbz"),
                file("姐姐的诱惑 第02話.cbz")
            )
        )
        val hits = scan(root)
        assertEquals(2, hits.size)
        assertEquals(setOf("最棒的她们", "姐姐的诱惑"), hits.map { it.first }.toSet())
    }

    /** 只有 01.cbz / 02.cbz 这种纯话号，且这一层没别的东西 → 一本 */
    @Test
    fun pure_chapter_number_cbz_in_one_folder_is_one_book() {
        val root = dir("漫画", dir("单行本", file("01.cbz"), file("02.cbz"), file("03.cbz")))
        assertEquals(listOf<Pair<String, String>>("单行本" to "multi"), scan(root))
    }

    /** 名字不相干的 cbz 不能被并成一本 */
    @Test
    fun unrelated_cbz_in_one_folder_are_not_merged() {
        val root = dir("漫画", dir("混合", file("海贼王.cbz"), file("火影忍者.cbz")))
        val hits = scan(root)
        assertEquals(2, hits.size)
        assertTrue(hits.all { it.second == "zip" })
    }

    // ---------------- 一个文件夹＝一部漫画 ----------------

    /**
     * 用户截图的结构：comic/书名/第NN話/图片，且图片还套了一层（第NN話/原图/）。
     * 应该是 comic 下面每个书名各一本，不能把每一话拆成一本书。
     */
    @Test
    fun book_folder_with_chapter_dirs_and_nested_images_is_one_book() {
        val root = dir(
            "comic",
            dir(
                "最棒的她们",
                dir("第01話", dir("原图", file("1.jpg"), file("2.jpg"))),
                dir("第02話", dir("原图", file("1.jpg")))
            ),
            dir(
                "姐姐的诱惑",
                dir("第01話", file("1.jpg")),
                dir("第02話", file("1.jpg"))
            )
        )
        val hits = scan(root)
        assertEquals(setOf("最棒的她们" to "folder", "姐姐的诱惑" to "folder"), hits.toSet())
    }

    /** 只有一话的书（书名/第01話/图片）也应算一本书，不能变成「一本叫第01話的漫画」 */
    @Test
    fun book_folder_with_single_chapter_dir_is_one_book() {
        val root = dir("comic", dir("斗破苍穹", dir("第01話", file("1.jpg"))))
        assertEquals(listOf<Pair<String, String>>("斗破苍穹" to "folder"), scan(root))
    }

    /** 话目录里放的是 cbz 也算这一本的话，不再往下拆 */
    @Test
    fun chapter_dirs_holding_cbz_stay_one_book() {
        val root = dir(
            "comic",
            dir("火影", dir("第01話", file("1.cbz")), dir("第02話", file("2.cbz")))
        )
        assertEquals(listOf<Pair<String, String>>("火影" to "folder"), scan(root))
    }

    /** 分类目录下面的书（名字不是话号）仍然各算一本 */
    @Test
    fun category_folder_still_splits_into_books() {
        val root = dir(
            "comic",
            dir(
                "热血",
                dir("火影", dir("第01話", file("1.jpg")), dir("第02話", file("1.jpg"))),
                dir("海贼", file("1.jpg"), file("2.jpg"))
            )
        )
        val hits = scan(root)
        assertEquals(setOf("火影" to "folder", "海贼" to "folder"), hits.toSet())
    }
}
