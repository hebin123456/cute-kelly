package com.quitkelly.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.quitkelly.app.KellyApp
import com.quitkelly.app.R
import com.quitkelly.app.data.AgentEntity
import com.quitkelly.app.data.ChatAttachment
import com.quitkelly.app.data.ChatMessageEntity
import com.quitkelly.app.data.ChatSessionEntity
import com.quitkelly.app.data.PendingAttachment
import com.quitkelly.app.ui.components.AgentEditorDialog
import com.quitkelly.app.ui.components.AgentPickerSheet
import com.quitkelly.app.ui.components.DeleteAgentDialog
import com.quitkelly.app.ui.components.KellyAvatar
import com.quitkelly.app.ui.components.KellyTopBar
import com.quitkelly.app.ui.components.MarkdownText
import com.quitkelly.app.ui.components.MessageBanner
import com.quitkelly.app.ui.vm.CallPhase
import com.quitkelly.app.ui.vm.ChatViewModel
import com.quitkelly.app.util.formatTime
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as? KellyApp ?: return
    val viewModel: ChatViewModel = viewModel(factory = ChatViewModel.factory(app.container))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val speechState by app.container.speechPlayer.state.collectAsStateWithLifecycle()

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(4)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addImages(uris)
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.addFile(uri)
    }

    // 拍照：把相机拍到的临时图片交给现有的图片导入流程
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = cameraUri
        if (success && uri != null) {
            viewModel.addImages(listOf(uri))
        }
        cameraUri = null
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val uri = createCameraImageUri(context)
            cameraUri = uri
            takePictureLauncher.launch(uri)
        }
    }

    fun launchCamera() {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        val uri = createCameraImageUri(context)
        cameraUri = uri
        takePictureLauncher.launch(uri)
    }

    val voicePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.startVoiceInput()
    }

    // 输入框直接语音输入（听写）：权限通过后把识别文字回填到输入框
    val dictationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.startDictation()
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.startCall()
    }

    fun requestVoiceInput() {
        if (!state.voiceMode) return
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startVoiceInput()
        } else {
            voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun requestDictation() {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startDictation()
        } else {
            dictationPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val listState = rememberLazyListState()
    val imeVisible = WindowInsets.isImeVisible
    var input by rememberSaveable { mutableStateOf("") }

    // 语音听写结果：把识别到的文字追加到输入框（已有文字则接在后面），随后消费掉事件
    val dictationResult by viewModel.dictationResult.collectAsStateWithLifecycle()
    LaunchedEffect(dictationResult) {
        dictationResult?.let { spoken ->
            if (spoken.isNotBlank()) {
                input = if (input.isBlank()) spoken else "$input$spoken"
            }
            viewModel.consumeDictation()
        }
    }
    var showSessions by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ChatSessionEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var showAgents by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showAgentEditor by remember { mutableStateOf(false) }
    var editingAgent by remember { mutableStateOf<AgentEntity?>(null) }
    var deleteAgentTarget by remember { mutableStateOf<AgentEntity?>(null) }
    val currentTitle = state.sessions.firstOrNull { it.id == state.currentSessionId }?.title
    val currentAgent = state.agents.firstOrNull { it.id == state.currentAgentId }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshKeyState()
        onPauseOrDispose { }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshKeyState()
    }

    val itemCount = state.messages.size + (if (state.isStreaming) 1 else 0)
    LaunchedEffect(itemCount, state.streamingText.length, imeVisible) {
        if (itemCount > 0) {
            // 键盘弹起/内容变化时重新滚到底部，避免最后一条消息被输入区遮挡
            runCatching { listState.animateScrollToItem(itemCount - 1) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        KellyTopBar(
            title = currentAgent?.name ?: "凯小丽",
            subtitle = currentAgent?.description?.ifBlank { "自定义智能体" }
                ?: currentTitle
                ?: "财经专家智能体 · 支持图片与文件",
            actions = {
                // 电话（常驻，高频）
                IconButton(
                    onClick = {
                        if (!state.hasApiKey) {
                            onOpenSettings()
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                viewModel.startCall()
                            } else {
                                callPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    enabled = !state.isStreaming && !state.callActive,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_call),
                        contentDescription = "语音通话",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                // 切换智能体（常驻）
                IconButton(
                    onClick = { showAgents = true },
                    enabled = !state.isStreaming,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Filled.Person,
                        contentDescription = "切换智能体",
                        modifier = Modifier.size(19.dp)
                    )
                }
                // 更多菜单：收纳低频操作，给标题留足空间
                Box {
                    IconButton(
                        onClick = { showMoreMenu = true },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "更多",
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (state.voiceMode) "语音模式：开" else "语音模式：关") },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_mic),
                                    contentDescription = null,
                                    tint = if (state.voiceMode) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            enabled = !state.isStreaming,
                            onClick = {
                                showMoreMenu = false
                                viewModel.toggleVoiceMode()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (state.autoSpeak) "自动语音回复：开" else "自动语音回复：关") },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_volume),
                                    contentDescription = null,
                                    tint = if (state.autoSpeak) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            enabled = !state.isStreaming,
                            onClick = {
                                showMoreMenu = false
                                viewModel.toggleAutoSpeak()
                            }
                        )
                        if (speechState.speaking) {
                            DropdownMenuItem(
                                text = { Text("停止朗读") },
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_speech_stop),
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    app.container.speechPlayer.stop()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("对话记录") },
                            leadingIcon = {
                                Icon(Icons.Filled.List, contentDescription = null, modifier = Modifier.size(20.dp))
                            },
                            enabled = !state.isStreaming,
                            onClick = {
                                showMoreMenu = false
                                showSessions = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("清空对话") },
                            leadingIcon = {
                                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(20.dp))
                            },
                            enabled = !state.isStreaming,
                            onClick = {
                                showMoreMenu = false
                                viewModel.clearChat()
                            }
                        )
                    }
                }
            }
        )

        if (!state.hasApiKey) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                MessageBanner(
                    text = "还没有配置 DeepSeek API Key，配置后即可开始对话。",
                    isError = false
                )
                TextButton(onClick = onOpenSettings) {
                    Text("去设置")
                }
            }
        }

        // 提示横幅放在消息列表上方，避免挤压底部消息导致遮挡
        state.callSummaryStatus?.let { summaryStatus ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                MessageBanner(
                    text = summaryStatus,
                    isError = summaryStatus.contains("失败") || summaryStatus.contains("未配置"),
                    onDismiss = viewModel::dismissCallSummaryStatus
                )
            }
        }
        state.error?.let { error ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                MessageBanner(text = error, onDismiss = viewModel::dismissError)
            }
        }
        speechState.error?.let { error ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                MessageBanner(
                    text = error,
                    onDismiss = { app.container.speechPlayer.clearError() }
                )
            }
        }
        state.voiceError?.let { error ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                MessageBanner(text = error, onDismiss = viewModel::dismissVoiceError)
            }
        }
        if (state.generationStopped) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                MessageBanner(
                    text = "已停止生成，回复保留到当前位置。",
                    isError = false,
                    onDismiss = viewModel::dismissGenerationStopped
                )
            }
        }
        if (state.queuedMessages.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                MessageBanner(
                    text = "有 ${state.queuedMessages.size} 条消息排队中，将在当前回复完成后依次发送。",
                    isError = false,
                    onDismiss = viewModel::clearQueue
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.messages.isEmpty() && !state.isStreaming) {
                item { WelcomeCard(currentAgent) }
            }
            items(state.messages, key = { it.id }) { message ->
                val attachments = remember(message.attachmentsJson) {
                    app.container.attachmentStore.fromJson(message.attachmentsJson)
                }
                MessageRow(
                    message = message,
                    attachments = attachments,
                    isSpeaking = speechState.speaking &&
                        speechState.activeKey == "chat:${message.id}",
                    isPaused = speechState.paused &&
                        speechState.activeKey == "chat:${message.id}",
                    canRecall = message.role == "user" && message.id == state.undoableUserMessageId,
                    onRecall = { viewModel.recallMessage() },
                    onStart = {
                        app.container.speechPlayer.toggle("chat:${message.id}", message.content)
                    },
                    onPause = { app.container.speechPlayer.pause() },
                    onResume = { app.container.speechPlayer.resume() },
                    onStop = { app.container.speechPlayer.stop() }
                )
            }
            if (state.isStreaming) {
                item {
                    StreamingRow(
                        text = state.streamingText,
                        agentName = currentAgent?.name ?: "凯小丽",
                        onStop = { viewModel.stopGeneration() }
                    )
                }
            }
        }

        if (!state.isStreaming && !imeVisible) {
            QuickPrompts(prompts = state.quickPrompts, onPick = viewModel::send)
            Spacer(Modifier.height(6.dp))
        }

        ChatInput(
            value = input,
            enabled = true,
            isStreaming = state.isStreaming,
            queuedCount = state.queuedMessages.size,
            onStop = { viewModel.stopGeneration() },
            onQueue = {
                val text = input
                input = ""
                viewModel.queueMessage(text)
            },
            onInterrupt = {
                val text = input
                input = ""
                viewModel.interruptWith(text)
            },
            onClearQueue = { viewModel.clearQueue() },
            pending = state.pendingAttachments,
            importing = state.importingAttachment,
            canSend = input.isNotBlank() || state.pendingAttachments.isNotEmpty(),
            onChange = { input = it },
            onSend = {
                val text = input
                input = ""
                viewModel.send(text)
            },
            onPickImage = {
                imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onTakePhoto = { launchCamera() },
            onPickFile = { filePicker.launch(arrayOf("*/*")) },
            onRemoveAttachment = viewModel::removeAttachment,
            agentName = currentAgent?.name ?: "凯小丽",
            voiceMode = state.voiceMode,
            listening = state.listening,
            voicePartialText = state.voicePartialText,
            onVoiceClick = { requestVoiceInput() },
            onVoiceStop = viewModel::stopVoiceInput,
            dictating = state.listening && !state.voiceMode && !state.callActive,
            onDictationClick = { requestDictation() },
            onDictationStop = viewModel::stopVoiceInput
        )
    }

    if (state.callActive) {
        CallScreen(
            agentName = currentAgent?.name ?: "凯小丽",
            agentEmoji = currentAgent?.emoji ?: "📈",
            status = state.callStatus,
            phase = state.callPhase,
            elapsedSeconds = state.callElapsedSeconds,
            muted = state.callMuted,
            speakerOn = state.callSpeakerOn,
            ringStyle = state.ringStyle,
            partialText = state.voicePartialText,
            dialogue = state.callDialogue,
            speaking = speechState.speaking,
            bargeInArmed = state.bargeInArmed,
            error = state.voiceError ?: state.error,
            onHangUp = { viewModel.endCall() },
            onToggleMute = { viewModel.toggleMute() },
            onToggleSpeaker = { viewModel.toggleSpeaker() },
            onCycleRing = { viewModel.cycleRingStyle() },
            onDismissError = {
                viewModel.dismissVoiceError()
                viewModel.dismissError()
            }
        )
    }
    }

    if (showAgents) {
        AgentPickerSheet(
            agents = state.agents,
            currentAgentId = state.currentAgentId,
            onSelect = { agentId ->
                app.container.speechPlayer.stop()
                viewModel.selectAgent(agentId)
                showAgents = false
            },
            onCreate = {
                showAgents = false
                editingAgent = null
                showAgentEditor = true
            },
            onEdit = { agent ->
                showAgents = false
                editingAgent = agent
                showAgentEditor = true
            },
            onDelete = { agent ->
                showAgents = false
                deleteAgentTarget = agent
            },
            onDismiss = { showAgents = false }
        )
    }

    if (showAgentEditor) {
        AgentEditorDialog(
            agent = editingAgent,
            onSave = { emoji, name, description, prompt ->
                viewModel.saveAgent(
                    id = editingAgent?.id,
                    emoji = emoji,
                    name = name,
                    description = description,
                    systemPrompt = prompt
                )
                showAgentEditor = false
            },
            onDismiss = { showAgentEditor = false }
        )
    }

    deleteAgentTarget?.let { agent ->
        DeleteAgentDialog(
            agent = agent,
            onConfirm = {
                viewModel.deleteAgent(agent)
                deleteAgentTarget = null
            },
            onDismiss = { deleteAgentTarget = null }
        )
    }

    if (showSessions) {
        ModalBottomSheet(onDismissRequest = { showSessions = false }) {
            SessionSheet(
                sessions = state.sessions.filter { it.agentId == state.currentAgentId },
                currentSessionId = state.currentSessionId,
                agentName = currentAgent?.name ?: "凯小丽",
                onSelect = { id ->
                    viewModel.selectSession(id)
                    showSessions = false
                },
                onRename = { session ->
                    showSessions = false
                    renameTarget = session
                    renameInput = session.title
                },
                onDelete = viewModel::deleteSession,
                onNew = {
                    viewModel.newSession()
                    showSessions = false
                }
            )
        }
    }

    val target = renameTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("对话名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.renameSession(target.id, renameInput)
                        renameTarget = null
                    },
                    enabled = renameInput.isNotBlank()
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("取消")
                }
            }
        )
    }
}

/** 在 cacheDir/camera 下创建空文件，返回可供相机写入的 content Uri。 */
private fun createCameraImageUri(context: android.content.Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}

@Composable
private fun SessionSheet(
    sessions: List<ChatSessionEntity>,
    currentSessionId: String?,
    agentName: String,
    onSelect: (String) -> Unit,
    onRename: (ChatSessionEntity) -> Unit,
    onDelete: (String) -> Unit,
    onNew: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 28.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "$agentName 的对话",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onNew) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("新建对话")
            }
        }
        Spacer(Modifier.height(4.dp))
        LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
            items(sessions, key = { it.id }) { session ->
                val selected = session.id == currentSessionId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                Color.Transparent
                            }
                        )
                        .clickable { onSelect(session.id) }
                        .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = session.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatTime(session.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onRename(session) }) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "重命名会话",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onDelete(session.id) }) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "删除会话",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeCard(agent: AgentEntity?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = agent?.emoji ?: "📈",
                        fontSize = 21.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "你好，我是${agent?.name ?: "凯小丽"}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = agent?.description?.ifBlank { "你的个人财经分析师" }
                            ?: "你的个人财经分析师",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "我可以结合今天的财经日报，帮你梳理市场主线、解读政策与行业影响。也可以直接发我截图、PDF 或数据文件，让我帮你读图表、提取要点、做分析。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MessageRow(
    message: ChatMessageEntity,
    attachments: List<ChatAttachment>,
    isSpeaking: Boolean,
    isPaused: Boolean,
    canRecall: Boolean = false,
    onRecall: () -> Unit = {},
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit
) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            KellyAvatar(32.dp)
            Spacer(Modifier.width(8.dp))
        }
        Surface(
            color = if (isUser) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surface
            },
            contentColor = if (isUser) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            tonalElevation = if (isUser) 0.dp else 1.dp,
            modifier = Modifier.widthIn(max = 330.dp)
        ) {
            Column {
                SelectionContainer {
                    Column(Modifier.padding(12.dp)) {
                        if (message.content.isNotBlank()) {
                            if (isUser) {
                                Text(
                                    text = message.content,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            } else {
                                MarkdownText(message.content)
                            }
                        }
                        if (attachments.isNotEmpty()) {
                            if (message.content.isNotBlank()) Spacer(Modifier.height(8.dp))
                            attachments.forEachIndexed { index, attachment ->
                                if (index > 0) Spacer(Modifier.height(6.dp))
                                AttachmentItem(attachment = attachment, isUser = isUser)
                            }
                        }
                    }
                }
                if (canRecall) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onRecall,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "撤回",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
                if (!isUser && message.content.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (!isSpeaking) {
                            TextButton(
                                onClick = onStart,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "朗读",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        } else {
                            TextButton(
                                onClick = if (isPaused) onResume else onPause,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                if (isPaused) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_speech_pause),
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (isPaused) "继续" else "暂停",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            TextButton(
                                onClick = onStop,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_speech_stop),
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "停止",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentItem(attachment: ChatAttachment, isUser: Boolean) {
    if (attachment.kind == "image") {
        AttachmentImage(
            path = attachment.path,
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (isUser) {
                        Color.White.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_file),
                contentDescription = null,
                tint = if (isUser) Color.White else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = attachment.name,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (isUser) Color.White else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (attachment.kind == "pdf") {
                        "PDF · ${attachment.pageCount} 页"
                    } else {
                        "文本文件"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) {
                        Color(0xCCFFFFFF)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

@Composable
private fun StreamingRow(text: String, agentName: String, onStop: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        KellyAvatar(32.dp)
        Spacer(Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.widthIn(max = 330.dp)
        ) {
            Column(Modifier.padding(12.dp)) {
                if (text.isBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "$agentName 正在思考…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    MarkdownText(text + "\n\n▍")
                }
                TextButton(
                    onClick = onStop,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_speech_stop),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("停止生成", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun QuickPrompts(prompts: List<String>, onPick: (String) -> Unit) {
    if (prompts.isEmpty()) return
    Column {
        Text(
            text = "推荐提问",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(prompts) { prompt ->
                AssistChip(
                    onClick = { onPick(prompt) },
                    label = { Text(prompt) }
                )
            }
        }
    }
}

@Composable
private fun PendingAttachmentsRow(
    attachments: List<PendingAttachment>,
    importing: Boolean,
    onRemove: (String) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(attachments, key = { it.id }) { attachment ->
            Box(modifier = Modifier.size(76.dp)) {
                if (attachment.kind == "image") {
                    AttachmentImage(
                        path = attachment.path,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_file),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = attachment.name,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { onRemove(attachment.id) },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(20.dp)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "移除附件",
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
        if (importing) {
            item {
                Box(
                    modifier = Modifier.size(76.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                }
            }
        }
    }
}

/** 语音听写进行中的提示条：显示实时识别文字，并提供“完成”按钮结束听写。 */
@Composable
private fun DictationStrip(partialText: String, onStop: () -> Unit) {
    val infiniteTransition = rememberInfiniteTransition(label = "dictatingPulse")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dictatingPulse"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_mic),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error.copy(alpha = alpha),
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (partialText.isNotBlank()) partialText else "正在聆听，请说话…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        TextButton(
            onClick = onStop,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
        ) {
            Text("完成", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ChatInput(
    value: String,
    enabled: Boolean,
    isStreaming: Boolean = false,
    queuedCount: Int = 0,
    onStop: () -> Unit = {},
    onQueue: () -> Unit = {},
    onInterrupt: () -> Unit = {},
    onClearQueue: () -> Unit = {},
    pending: List<PendingAttachment>,
    importing: Boolean,
    canSend: Boolean,
    onChange: (String) -> Unit,
    onSend: () -> Unit,
    onPickImage: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    agentName: String,
    voiceMode: Boolean = false,
    listening: Boolean = false,
    voicePartialText: String = "",
    onVoiceClick: () -> Unit = {},
    onVoiceStop: () -> Unit = {},
    dictating: Boolean = false,
    onDictationClick: () -> Unit = {},
    onDictationStop: () -> Unit = {}
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
        ) {
            if (pending.isNotEmpty() || importing) {
                Spacer(Modifier.height(8.dp))
                PendingAttachmentsRow(
                    attachments = pending,
                    importing = importing,
                    onRemove = onRemoveAttachment
                )
            }
            if (dictating) {
                DictationStrip(
                    partialText = voicePartialText,
                    onStop = onDictationStop
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (voiceMode) {
                    // 语音模式：左侧麦克风按钮，点击开始/停止识别
                    IconButton(
                        onClick = { if (listening) onVoiceStop() else onVoiceClick() },
                        enabled = enabled,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (listening) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary
                            )
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_mic),
                            contentDescription = if (listening) "停止录音" else "开始语音输入",
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                } else {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            enabled = enabled && !importing
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_attach),
                                contentDescription = "添加附件",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("拍照") },
                                onClick = {
                                    menuExpanded = false
                                    onTakePhoto()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("从相册选择") },
                                onClick = {
                                    menuExpanded = false
                                    onPickImage()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("发送文件（PDF / txt / csv 等）") },
                                onClick = {
                                    menuExpanded = false
                                    onPickFile()
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = onChange,
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = when {
                                listening && voicePartialText.isNotBlank() -> voicePartialText
                                listening -> "正在聆听…"
                                voiceMode -> "点麦克风说话，自动发送"
                                isStreaming -> "输入内容，可排队或插话…"
                                else -> "发消息给$agentName…"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    maxLines = 1,
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    textStyle = MaterialTheme.typography.bodyMedium,
                    enabled = enabled && !voiceMode,
                    trailingIcon = {
                        if (!voiceMode) {
                            IconButton(
                                onClick = { if (dictating) onDictationStop() else onDictationClick() },
                                enabled = enabled && !importing && !isStreaming
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_mic),
                                    contentDescription = if (dictating) "停止语音输入" else "语音输入（说话转文字）",
                                    tint = if (dictating) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary.copy(
                                        alpha = if (isStreaming) 0.4f else 1f
                                    ),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                )
                Spacer(Modifier.width(8.dp))
                if (isStreaming) {
                    // 回复中：有输入时提供“排队/插话”，否则显示停止生成
                    if (canSend) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = onQueue,
                                enabled = enabled,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("排队", style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(
                                onClick = onInterrupt,
                                enabled = enabled,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("插话", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    } else {
                        IconButton(
                            onClick = onStop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_speech_stop),
                                contentDescription = "停止生成",
                                tint = MaterialTheme.colorScheme.onError
                            )
                        }
                    }
                } else {
                    IconButton(
                        onClick = onSend,
                        enabled = enabled && canSend,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "发送",
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentImage(path: String, modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext as? KellyApp
    val bitmap by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            app?.container?.attachmentStore?.loadThumbnail(path, 720)?.asImageBitmap()
        }
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_file),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 语音通话全屏界面：像打电话一样与智能体连续对话。 */
@Composable
private fun CallScreen(
    agentName: String,
    agentEmoji: String,
    status: String,
    phase: CallPhase,
    elapsedSeconds: Long,
    muted: Boolean,
    speakerOn: Boolean,
    ringStyle: Int,
    partialText: String,
    dialogue: List<Pair<String, String>>,
    speaking: Boolean,
    bargeInArmed: Boolean,
    error: String?,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onCycleRing: () -> Unit,
    onDismissError: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "callPulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "callPulse"
    )
    val isConnecting = phase == CallPhase.DIALING || phase == CallPhase.CONNECTING

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(enabled = false) { }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "语音通话",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(44.dp))

            // 头像：拨号/接通阶段呼吸脉动，通话中聆听/说话时脉动
            val avatarScale = if (isConnecting || speaking || status.contains("聆听")) pulse else 1f
            Box(contentAlignment = Alignment.Center) {
                Surface(
                    modifier = Modifier
                        .size(112.dp)
                        .clip(CircleShape)
                        .scale(avatarScale),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                ) { }
                Surface(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(agentEmoji, style = MaterialTheme.typography.displayMedium)
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Text(agentName, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))

            if (isConnecting) {
                // 拨号/接通中：动态省略号 + 通话计时起点
                Text(
                    text = status.ifBlank { "正在接通…" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "· · ·",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                )
            } else {
                // 通话中：状态 + 计时
                Text(
                    text = status.ifBlank { "通话中" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = formatCallDuration(elapsedSeconds),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 来电铃声样式切换（点击试听）
            Spacer(Modifier.height(14.dp))
            val ringNames = listOf("经典", "轻柔", "急促")
            TextButton(onClick = onCycleRing) {
                Text(
                    text = "铃声：${ringNames.getOrNull(ringStyle) ?: "经典"}（点击试听/切换）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(12.dp))

            // 通话对话记录：可滚动查看完整内容，自动滚到底部
            val callListState = rememberLazyListState()
            LaunchedEffect(dialogue.size, partialText) {
                if (dialogue.isNotEmpty()) {
                    runCatching { callListState.animateScrollToItem(dialogue.size - 1) }
                }
            }
            if (!isConnecting) {
                LazyColumn(
                    state = callListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(dialogue.size) { index ->
                        val (role, text) = dialogue[index]
                        val isUser = role == "user"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (isUser) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (isUser) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.widthIn(max = 320.dp)
                            ) {
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                    // 正在聆听时的实时识别文字（临时气泡）
                    if (partialText.isNotBlank()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Start
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Text(
                                        text = partialText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            if (error != null) {
                Spacer(Modifier.height(12.dp))
                MessageBanner(text = error, onDismiss = onDismissError)
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = if (bargeInArmed) "回复中 · 直接开口即可打断" else "直接说话即可交流，无需点发送",
                style = MaterialTheme.typography.bodySmall,
                color = if (bargeInArmed) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))

            // 控制按钮：静音 / 挂断 / 免提
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 静音
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onToggleMute,
                        enabled = !isConnecting,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(
                                if (muted) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                    ) {
                        Icon(
                            painter = painterResource(
                                if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic
                            ),
                            contentDescription = if (muted) "取消静音" else "静音",
                            tint = if (muted) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (muted) "已静音" else "静音",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.width(32.dp))

                // 挂断
                IconButton(
                    onClick = onHangUp,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_call_end),
                        contentDescription = "挂断",
                        tint = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.size(32.dp)
                    )
                }

                Spacer(Modifier.width(32.dp))

                // 免提
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onToggleSpeaker,
                        enabled = !isConnecting,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(
                                if (speakerOn) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_speaker),
                            contentDescription = if (speakerOn) "关闭免提" else "开启免提",
                            tint = if (speakerOn) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (speakerOn) "免提中" else "免提",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 把秒数格式化为 mm:ss（超过一小时显示 h:mm:ss）。 */
private fun formatCallDuration(totalSeconds: Long): String {
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}
