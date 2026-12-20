# 本地漫画（LocalComic）

本地漫画阅读器，Kotlin + Jetpack Compose，最低支持 Android 11（API 30）。

支持 **CBZ / ZIP / PDF / 图片文件夹 / 多选图片**，按文件名自然排序，压缩包里的子文件夹自动当成一话。

## 功能对照

| 需求 | 实现位置 |
| --- | --- |
| 首页漫画页 / 导入页 / 收藏页，底部导航 | `MainActivity.kt`、`ui/Components.kt`（`BottomTabBar`） |
| 顶部搜索栏 + 搜索图标 | `ui/Components.kt`（`HomeTopBar`） |
| 一屏 6~8 本 | `ui/HomeScreen.kt`（两列，行高按可用高度 ÷ 3.35，露出三行整 + 第四行的一点） |
| 没有封面用默认封面 | `ui/Components.kt`（`ComicCover`，读第一页；失败用渐变封面） |
| 收藏 | `data/Repo.kt`（`toggleFavorite`） |
| 默认从上往下阅读 | `ui/ReaderScreen.kt`（`VerticalReader`，LazyColumn 连续滚动） |
| 也有从左往右翻页 | 同一文件 `HorizontalReader`，菜单里一键切换，设置会记住 |
| 阅读时全屏 | `ReaderImmersive()`（隐藏状态栏/导航栏，退出恢复） |
| 点屏幕出现按钮：目录 / 上一话 / 下一话 / 总进度条 | `ReaderMenu()`、`CatalogSheet()` |
| 图片自动排序 | `comic/ComicSource.kt`（`compareNatural`，2 在 10 前面） |
| 避免上下滚动黑屏 | 见下节 |
| 排序：默认（拼音 → 长度 → 末尾数字）、最近更新、阅读次数 | `util/Txt.kt` |
| 搜索：含字量排序 | `util/Txt.kt`（`searchScore` / `search`） |
| 自动记录阅读进度 | `data/Repo.kt`（`saveProgress`，600ms 合并写盘） |
| 各种漫画格式 | `comic/ComicSource.kt`（CBZ/ZIP、PDF、文件夹、多图） |
| 请求媒体与文件权限 | `AndroidManifest.xml` + `MainActivity`；扫描走 SAF 授权 |
| 图片目录和 cbz 混在同一本里不拆成两本 | `comic/Scanner.kt`（`mixedIsOneBook`）+ `ComicSource.folderDoc`（文件夹里的 cbz 也算一话） |
| 同一话的图片和 cbz 只算一话 | `ComicSource.buildFolderDoc`（`sameChapter` / `sameContent` 去重） |

## 上下滚动为什么不会黑屏

这是同类阅读器最容易翻车的地方，处理分散在几个文件里：

1. **先量好尺寸再排版**：进入一话时先读取每页图片的宽高（`ComicSession.prepareChapter`），
   列表里每项用 `aspectRatio` 固定高度。占位高度准确 → 不会出现「高度收缩成 0、整屏全黑」。
2. **长条图切块**：宽高比超过 2.6 的页（webtoon）用 `BitmapRegionDecoder` 只解码其中一块，
   一页拆成若干块滑过去。避免 `800×20000` 的图一次分配几十 MB 被系统直接杀掉。
3. **降采样 + RGB_565**：按屏幕宽度算 `inSampleSize`，并且不用 ARGB_8888，内存占用减半。
4. **不手工 recycle**：位图统一进 `LruCache`（按字节计，约占可用堆 1/6），交给 GC，
   不会出现「刚画上去就被回收」的黑块。
5. **预取下一页**：当前页变化时在 IO 线程提前解下一页，滑动时基本不空窗。
6. **占位色不是纯黑**：页面占位用 `#1B1B21`，即使某一页解码失败也是深灰卡片，而不是黑洞。
7. **单线程解码**：`PdfRenderer` 与 `ZipFile` 都不是线程安全的，统一在 `synchronized` 里取图，
   失败返回 null 由界面兜底。

## 阅读缓存与跳页（2026-12-15 修）

- **退出阅读页不再关会话、不清位图缓存**：同一本漫画再次打开直接沿用上次的清单、每页宽高比和已解码的 LruCache；
  换看另一本时 `ComicStore.open()` 会自己关掉旧会话并清空缓存，不会越积越多。
- **进度条跳页 / 目录跳章**：尺寸预读的 `LaunchedEffect` 只以 `chapter` 为键，同一话内拖动进度条不打断
  整话的续扫，另用 `(chapter, seekTick)` 只补目标页附近几页；同一话内跳页不清 `ready`，不会卡在
  「正在读取画面…」。落点用**全局页号**在 `items` 中找块。
- **无分章节 / 长条本拖进度条落点漂移**：列表 `items` 会随着宽高比补到、长图切块数变化而重建。
  之前 item key 带着 `tiles`，切块数一变 key 就变，`LazyColumn` 锚不住当前页，前面多出来的块会把画面顶到
  别的页；现在 key 只用 `page:tile`，并在每次 `items` 重建时按新的下标重新对齐目标页，落稳（`landedTick`）
  之前不上报页码，避免未滚动时第 0 项把页码冲回 0。
- **宽高预读与解码共用一把锁**：`boundsOf()` 也走 `synchronized(lock)`，`PdfRenderer` / `ZipFile` 不再并发访问，
  进度条跳页时不会因预读尺寸与界面解码撞车而返回空图；`ratios` 改成 `ConcurrentHashMap`。
- **滑到底页码停在 26/27**：最后一页常比屏幕矮，滚到底时上一页会露出一小条成为第一个可见项，
  页码一直按它算，于是显示着最后一页却停在倒数第二页、进度 96%，看起来像最后一页没加载也滑不动。
  现在列表到底（`!canScrollForward`）时改取最后一个带页码的可见项，未到底仍取最上面那页。

## 扫描规则（哪些目录算一本书）

`comic/Scanner.kt` 纯 JVM 实现，每一层都按同一套规则走：

1. 压缩包（cbz/zip）与 PDF 出现在哪一层就各算一本；
2. 子目录里只要有内容（图片 / cbz / pdf）就一定往下钻，不会因为「只有一个子目录」被跳过；
3. 本层没有装内容的子目录时，有散图就把这一层算一本；已经收过 cbz 的目录不会再算一本；
4. 多个子目录都直接装图、名字像「第1话 / 01 / ch01」→ 外层算一本多话；
5. **本层同时有 cbz 和装图的子目录、名字都像章节 → 整层算一本**，例如：

```
漫画/                     ← 算一本《漫画》，两话
├─ 第一章的图片/ 1.jpg 2.jpg
└─ 第二章.cbz
```

   合并后 `folderDoc` 会把根目录里的 cbz 也当成一话（`PageRef.zipUri` 记住页来自哪个压缩包，
   `ComicSession` 按 uri 缓存内部 ZipFile），章节按名字自然排序。为了不把「分类里两本不同的书」
   并成一本，名字完全不像章节（例如 `海贼/` + `火影.cbz`）时不合并；PDF 也暂不参与合并。

6. **同一话既有图片目录又有 cbz → 只算一话**（`ComicSource.buildFolderDoc`），例如：

```
漫画/                       ← 一本《漫画》，一话
├─ 第一话的图片/ 1.jpg 2.jpg
└─ 第一话.cbz
```

   还有一种名字对不齐的情况（`漫画/` 里放着 `[鸽天尊] 白衣剑仙 第一章….cbz`，
   图片却在 `漫画/白衣剑仙/第01話/`）：只要这一层只有 1 个 cbz + 1 个图片目录、且目录里还有
   `第01話` 这类章节子目录，就按同一本处理；章节层再用 `sameContent` 兜一次（页数相同 + 名字有包含关系 +
   一边来自 cbz 一边来自图片目录 = 同一话）。

   判定用 `ComicSource.sameChapter`：名字归一化（去扩展名、空白标点、`的图片 / 漫画 / 原图 / 高清`
   这类尾巴）后相同，或一方只是在前面多了系列名（`斗破苍穹 第1话` vs `第1话`）就算同一话；
   多出来的部分里还有别的编号（`第1话-第2话合集`）、或 `第1话上 / 第1话下` 这种上下半篇不合并。
   重复时保留页数多的那份（页数一样多留图片目录），显示名取更干净的那个。
   目录里再出现同名两话，说明两份内容确实不同，告诉我再加规则。

每次扫描都会清掉「已被合并进这本书」的旧条目（`ComicSource.isInside` 按解码后的文档路径判断，
`.../tree/xxx` 与 `.../document/xxx` 两种写法都能识别），所以之前扫出来的重复卡片会在下次扫描时消失。

## 目录结构

```
app/src/main/java/com/localcomic/app/
├─ MainActivity.kt            书架 / 收藏 / 导入三页 + 长按管理
├─ data/Models.kt             Comic、排序、阅读方向、设置
├─ data/Repo.kt               library.json 读写、进度；扫描规则在 comic/Scanner.kt
├─ comic/Scanner.kt           文件夹扫描规则（哪些目录算一本书，纯 JVM 可测）
├─ comic/ComicSource.kt       来源识别、自然排序、话切分、同话去重、文件夹+cbz 混合章节、封面
├─ comic/ComicSession.kt      压缩包/PDF/内嵌 cbz 句柄、宽高探测、按块取图、LruCache
├─ comic/CoverCache.kt        书架封面缓存
├─ ui/Theme.kt                白色书架 / 深色阅读
├─ ui/Components.kt           封面、搜索栏、排序、底部导航
├─ ui/HomeScreen.kt           两列书架
├─ ui/ImportScreen.kt         选文件夹 / 多选文件
└─ ui/ReaderScreen.kt         上下滚动 + 左右翻页 + 菜单 + 目录
```

## 编译

```bash
# 需要 JDK 17+、Android SDK 34+
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest     # 41 个纯 JVM 用例：自然排序、话切分、zip 解析、格式识别、19 个文件夹扫描场景、混合章节拼接与同话去重
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

## 几个可调项

- 一屏几本：`ui/HomeScreen.kt` 里 `(maxHeight - gap * 2) / 3.35f` 的 `3.35f` 改大（一屏更少）或改小（更多）即可；列数在 `GridCells.Fixed(2)`。
- 长图切块高度：`comic/ComicSession.kt` 的 `MAX_TILE_RATIO`（默认 2.6 屏高）。
- 默认阅读方向：`data/Models.kt` 的 `ReaderSettings(readMode = ReadMode.VERTICAL)`。
- 页与页之间的留白：`ui/ReaderScreen.kt` 的 `PageView`（当前无间隙，连成一整条）。

## 已知限制

- 不支持 CBR / RAR、7z、MOBI —— 解压 RAR 需要第三方库，没引。
- 扫描只读文件名与大小；封面是打开时才生成，第一次进书架会有一点点加载。
- CBZ 第一次打开会复制一份到应用缓存（`cache/cbz`），为了能随机读页；删掉原文件不影响已复制的。
- 图片编辑（裁剪、旋转）没做，漫画阅读通常不需要。
