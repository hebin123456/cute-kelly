package com.quitkelly.app.data

import android.content.Context
import android.net.Uri
import com.quitkelly.app.ai.AiMessage
import com.quitkelly.app.ai.DeepSeekClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * 记忆库：把文字 / 文件转成可长期保存、可检索的记忆条目。
 * 检索用轻量的关键词 + 字符重合度打分，避免引入向量库依赖。
 */
class MemoryRepository(
    context: Context,
    private val dao: MemoryDao,
    private val extractor: MemoryExtractor,
    private val attachmentStore: AttachmentStore,
    private val deepSeekClient: DeepSeekClient,
    private val secretStore: SecretStore,
    private val settings: SettingsRepository
) {
    private val appContext = context.applicationContext

    val allFlow: Flow<List<MemoryEntity>> = dao.allFlow()

    suspend fun count(): Int = dao.count()

    suspend fun addText(raw: String): Result<MemoryEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val text = raw.trim()
            require(text.isNotBlank()) { "记忆内容不能为空" }
            require(text.length <= MAX_CHARS) { "单条记忆不能超过 $MAX_CHARS 字" }
            dao.insert(
                MemoryEntity(
                    title = makeTitle(text),
                    kind = "text",
                    sourceName = "手动输入",
                    content = text,
                    summary = makeSummary(text),
                    tags = "",
                    charCount = text.length,
                    createdAt = System.currentTimeMillis()
                )
            ).let { id -> dao.getById(id)!! }
        }
    }

    /**
     * 导入文件。PPTX / DOCX / 文本文件直接提取文字；PDF 先渲染成图片交给 AI 识别成文字。
     */
    suspend fun addFile(uri: Uri): Result<MemoryEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val extracted = extractor.extractFromUri(uri).getOrThrow()
            var content = extracted.content.trim()

            if (extracted.kind == "pdf" && content.isBlank()) {
                content = recognizePdf(extracted.sourceName, uri)
            }
            require(content.isNotBlank()) { "未能从文件中提取到可记忆的文字内容" }
            require(content.length <= MAX_CHARS) {
                "内容过长（${content.length} 字），请精简到 $MAX_CHARS 字以内"
            }

            dao.insert(
                MemoryEntity(
                    title = extracted.title.ifBlank { makeTitle(content) },
                    kind = extracted.kind,
                    sourceName = extracted.sourceName,
                    content = content,
                    summary = makeSummary(content),
                    tags = extracted.kind,
                    charCount = content.length,
                    createdAt = System.currentTimeMillis()
                )
            ).let { id -> dao.getById(id)!! }
        }
    }

    private suspend fun recognizePdf(fileName: String, uri: Uri): String {
        val apiKey = secretStore.apiKey()
        require(apiKey.isNotBlank()) { "识别 PDF 内容需要先在设置中配置 API Key" }

        // 复制一份到应用私有目录，供渲染使用
        val dir = java.io.File(appContext.filesDir, "memory_pdf").apply { mkdirs() }
        val target = java.io.File(dir, "${System.currentTimeMillis()}.pdf")
        try {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                java.io.FileOutputStream(target).use { out -> input.copyTo(out) }
            } ?: error("无法读取 PDF 文件")
            val images = attachmentStore.renderPdfImages(target.absolutePath)
            require(images.isNotEmpty()) { "PDF 渲染失败，可能是扫描件或加密文件" }

            val prompt = buildString {
                append("请把以下 PDF 文件（文件名：$fileName）逐页的所有文字内容完整、准确地转录出来。")
                appendLine()
                append("保留标题、段落结构和关键数据（数字、日期、名称），不要总结、不要遗漏。")
                append("只输出转录的正文，不要任何解释。")
            }
            return deepSeekClient.complete(
                apiKey = apiKey,
                model = settings.snapshot().model,
                messages = listOf(AiMessage("user", prompt, images)),
                temperature = 0.1
            ).trim()
        } finally {
            target.delete()
        }
    }

    /**
     * 保存一次语音通话的小结。内容由 AI 生成，附原始对话，便于后续检索与回顾。
     */
    suspend fun addCallSummary(
        agentName: String,
        summary: String,
        transcript: String
    ): Result<MemoryEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanSummary = summary.trim().ifBlank { "（本次通话未生成小结）" }
            val content = buildString {
                append(cleanSummary)
                if (transcript.isNotBlank()) {
                    appendLine().appendLine()
                    appendLine("【通话原文】")
                    append(transcript.take(MAX_CHARS - cleanSummary.length - 100))
                }
            }.take(MAX_CHARS)
            dao.insert(
                MemoryEntity(
                    title = "与$agentName 的通话小结",
                    kind = "call",
                    sourceName = "语音通话",
                    content = content,
                    summary = makeSummary(cleanSummary),
                    tags = "通话,$agentName",
                    charCount = content.length,
                    createdAt = System.currentTimeMillis()
                )
            ).let { id -> dao.getById(id)!! }
        }
    }

    suspend fun delete(id: Long) = dao.delete(id)

    suspend fun clearAll() = dao.clearAll()

    /**
     * 根据查询从记忆库检索最相关的若干条，用字符二元组重合度 + 关键词命中打分。
     */
    suspend fun search(query: String, limit: Int = 5): List<MemoryEntity> {
        val q = normalize(query)
        if (q.isBlank()) return dao.recent(limit)
        val qGrams = bigrams(q)
        val keywords = q.split(Regex("[\\s,，。！？、；;：:]")).filter { it.length >= 2 }
        return dao.recent(MAX_SEARCH_POOL)
            .map { memory ->
                val haystack = normalize(memory.title + " " + memory.summary + " " + memory.content)
                val grams = bigrams(haystack)
                val overlap = if (qGrams.isEmpty()) 0 else qGrams.count { it in grams }
                val gramScore = overlap.toDouble() / qGrams.size.toDouble()
                val keywordScore = keywords.count { haystack.contains(it) }.toDouble() /
                    keywords.size.coerceAtLeast(1).toDouble()
                val recency = ((memory.createdAt - (System.currentTimeMillis() - THIRTY_DAYS_MS))
                    .toDouble() / THIRTY_DAYS_MS.toDouble()).coerceIn(0.0, 1.0)
                val score = gramScore * 0.55 + keywordScore * 0.35 + recency * 0.10
                memory to score
            }
            .filter { it.second > 0.05 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * 构造注入 system prompt 的记忆文本，控制总长度。
     */
    suspend fun buildMemoryContext(query: String): String {
        val hits = search(query, limit = 5)
        if (hits.isEmpty()) return ""
        return buildString {
            appendLine("【长期记忆（用户此前告诉你并希望记住的内容，回答时请优先参考）】")
            hits.forEachIndexed { index, memory ->
                appendLine("${index + 1}. [${memory.sourceName}] ${memory.title}")
                appendLine(memory.content.take(PER_MEMORY_CHARS))
                appendLine()
            }
        }.trim().take(MAX_CONTEXT_CHARS)
    }

    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("[\\s\\p{Punct}]+"), "")

    private fun bigrams(text: String): Set<String> {
        if (text.length < 2) return setOf(text)
        return (0 until text.length - 1).mapTo(LinkedHashSet()) { text.substring(it, it + 2) }
    }

    private fun makeTitle(text: String): String =
        text.lineSequence().firstOrNull().orEmpty().trim().replace(Regex("\\s+"), " ")
            .take(24).ifBlank { "新记忆" }

    private fun makeSummary(text: String): String =
        text.replace(Regex("\\s+"), " ").take(160)

    private companion object {
        const val MAX_CHARS = 40_000
        const val MAX_SEARCH_POOL = 200
        const val PER_MEMORY_CHARS = 1_500
        const val MAX_CONTEXT_CHARS = 8_000
        const val THIRTY_DAYS_MS = 30L * 24 * 60 * 60 * 1000
    }
}
