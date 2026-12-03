package com.quitkelly.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.quitkelly.app.KellyApp
import com.quitkelly.app.data.MemoryEntity
import com.quitkelly.app.ui.components.KellyTopBar
import com.quitkelly.app.ui.components.MessageBanner
import com.quitkelly.app.ui.components.SectionTitle
import com.quitkelly.app.ui.vm.MemoryViewModel
import com.quitkelly.app.util.formatTime

@Composable
fun MemoryScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as? KellyApp ?: return
    val viewModel: MemoryViewModel = viewModel(factory = MemoryViewModel.factory(app.container))
    val state by viewModel.state.collectAsStateWithLifecycle()

    var draft by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var expandedId by remember { mutableStateOf<Long?>(null) }
    val query = state.query
    val visibleMemories = remember(state.memories, query) {
        if (query.isBlank()) {
            state.memories
        } else {
            val q = query.trim()
            state.memories.filter {
                it.title.contains(q, true) || it.summary.contains(q, true) ||
                    it.content.contains(q, true) || it.sourceName.contains(q, true)
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.addFile(uri) }

    LaunchedEffect(state.message) {
        state.message?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        KellyTopBar(
            title = "记忆库",
            subtitle = "告诉凯小丽的内容会长期记住，对话时自动参考",
            actions = {
                if (state.count > 0) {
                    IconButton(onClick = { confirmClear = true }) {
                        Icon(Icons.Filled.Delete, contentDescription = "清空记忆库")
                    }
                }
            }
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                MessageBanner(
                    text = "支持文字，以及 PDF / PPTX / DOCX / TXT 文件。导入后可在对话中直接提问，凯小丽会自动引用相关记忆。"
                )
            }

            item {
                AddMemoryCard(
                    draft = draft,
                    importing = state.importing,
                    onDraftChange = { draft = it },
                    onAddText = {
                        viewModel.addText(draft)
                        draft = ""
                    },
                    onPickFile = { filePicker.launch(arrayOf("*/*")) }
                )
            }

            state.error?.let { error ->
                item {
                    MessageBanner(text = error, isError = true, onDismiss = viewModel::consumeMessage)
                }
            }

            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = viewModel::onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索记忆…") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                SectionTitle(
                    text = if (query.isBlank()) {
                        "已记住 ${state.count} 条"
                    } else {
                        "找到 ${visibleMemories.size} 条"
                    }
                )
            }

            if (visibleMemories.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (query.isBlank()) {
                                "还没有记忆，添加文字或导入文件试试"
                            } else {
                                "没有匹配的记忆"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            items(visibleMemories, key = { it.id }) { memory ->
                MemoryCard(
                    memory = memory,
                    expanded = expandedId == memory.id,
                    onToggle = {
                        expandedId = if (expandedId == memory.id) null else memory.id
                    },
                    onDelete = { viewModel.delete(memory.id) }
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空记忆库") },
            text = { Text("确定删除全部 ${state.count} 条记忆吗？此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearAll()
                    confirmClear = false
                }) {
                    Text("清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun AddMemoryCard(
    draft: String,
    importing: Boolean,
    onDraftChange: (String) -> Unit,
    onAddText: () -> Unit,
    onPickFile: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 80.dp, max = 200.dp),
                placeholder = { Text("输入想让凯小丽记住的内容，例如：我的投资偏好、常用术语…") },
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onAddText,
                    enabled = draft.isNotBlank() && !importing
                ) {
                    Text("记住这段文字")
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onPickFile, enabled = !importing) {
                    Text("导入文件")
                }
                if (importing) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun MemoryCard(
    memory: MemoryEntity,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (memory.kind) {
                            "pdf" -> "P"
                            "pptx" -> "T"
                            "docx" -> "W"
                            else -> "记"
                        },
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = memory.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${memory.sourceName} · ${memory.charCount} 字 · ${formatTime(memory.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (expanded) memory.content else memory.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis
            )
            TextButton(onClick = onToggle, modifier = Modifier.height(32.dp)) {
                Text(if (expanded) "收起" else "展开全文")
            }
        }
    }
}
