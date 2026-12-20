package com.localcomic.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import com.localcomic.app.data.Repo
import kotlinx.coroutines.launch

/** 导入页：选文件夹（自动找书）/ 选压缩包与 PDF / 清理失效 */
@Composable
fun ImportScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val data by Repo.data.collectAsState()
    val scope = rememberCoroutineScope()

    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }

    fun startScan() {
        if (scanning) return
        scope.launch {
            scanning = true
            message = null
            scanned = 0
            val result = Repo.scanFolder { scanned = it }
            scanning = false
            message = buildString {
                append(if (result.added > 0) "新增 ${result.added} 本" else "没有发现新漫画")
                append("，书架共 ${result.total} 本")
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val name = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
            Repo.rememberFolder(uri, name)
            startScan()
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            scanning = true
            message = null
            val r = Repo.importUris(uris)
            scanning = false
            message = if (r.added > 0) "导入 ${r.added} 本，书架共 ${r.total} 本"
            else "这些文件已经在书架里了"
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(HomeBg)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp)
    ) {
        Text(
            "选一个存放漫画的文件夹，应用会自动找出「压缩包 / PDF / 图片文件夹」，并按话分好。",
            color = TextSub,
            fontSize = 12.5.sp
        )

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("CBZ", "ZIP", "PDF", "图片文件夹").forEach { FormatChip(it) }
        }

        Spacer(Modifier.height(16.dp))

        Surface(color = CardBg, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.FolderOpen, null,
                        tint = Accent, modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "漫画文件夹", color = TextMain, fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = data.folderName ?: "尚未选择文件夹",
                    color = if (data.folderName == null) TextSub else TextMain,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(14.dp))
                Row {
                    Button(
                        onClick = { folderPicker.launch(null) },
                        enabled = !scanning,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Accent,
                            contentColor = Color.White
                        )
                    ) {
                        Text(if (data.folderUri == null) "选择文件夹" else "重新选择", fontSize = 13.sp)
                    }
                    if (data.folderUri != null) {
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(
                            onClick = { startScan() },
                            enabled = !scanning,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("扫描新增", fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Surface(color = CardBg, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.InsertDriveFile, null,
                        tint = Color(0xFF7C9EB2), modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "单独选文件", color = TextMain, fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Text(
                    "可以一次多选：CBZ / ZIP 压缩包、PDF、或者一话的图片（多选图片会合成一本）。",
                    color = TextSub,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    enabled = !scanning,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("选择文件", fontSize = 13.sp)
                }
            }
        }

        if (scanning) {
            Spacer(Modifier.height(16.dp))
            Column {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = Accent,
                    trackColor = Stroke
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = Accent
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("正在扫描… 已找到 $scanned 本", color = TextSub, fontSize = 12.sp)
                }
            }
        }

        message?.let {
            Spacer(Modifier.height(14.dp))
            Surface(color = CardBg, shape = RoundedCornerShape(10.dp)) {
                Text(
                    it, color = TextMain, fontSize = 12.5.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatBox("漫画", data.comics.size.toString(), Modifier.weight(1f))
            StatBox("收藏", data.comics.count { it.favorite }.toString(), Modifier.weight(1f))
            StatBox(
                "已读",
                data.comics.count { it.readProgress > 0.001f }.toString(),
                Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(16.dp))
        TextButton(
            onClick = {
                scope.launch {
                    val n = Repo.pruneMissing()
                    message = if (n > 0) "已清理 $n 本失效条目" else "没有失效条目"
                }
            },
            enabled = !scanning
        ) {
            Text("清理已失效的条目", color = TextSub, fontSize = 12.5.sp)
        }

        Text(
            "读图顺序按文件名自然排序（2 在 10 前面），压缩包里的子文件夹会自动当成一话；" +
                "扫描只读取文件名与大小，不会移动或修改原文件。",
            color = Color(0xFF8B857C),
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
private fun FormatChip(text: String) {
    Surface(color = AccentSoft, shape = RoundedCornerShape(50)) {
        Text(
            text, color = Color(0xFF9A5A25), fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun StatBox(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(color = CardBg, shape = RoundedCornerShape(12.dp), modifier = modifier) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(label, color = TextSub, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
