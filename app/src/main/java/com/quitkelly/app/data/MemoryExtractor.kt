package com.quitkelly.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ExtractedMemory(
    val title: String,
    val kind: String,
    val sourceName: String,
    val content: String
)

/**
 * 把文字 / 文本文件 / PPTX / DOCX / PDF 解析成可保存、可检索的纯文本。
 * PPTX、DOCX 本质是 ZIP + XML，用标准库即可提取文字，无需额外依赖。
 * PDF 没有可靠的纯 JVM 文本提取（原生 PdfRenderer 只能渲染图片），
 * 因此返回占位内容，由调用方把文件作为图片交给 AI 识别后补充。
 */
class MemoryExtractor(context: Context) {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    suspend fun extractFromUri(uri: Uri): Result<ExtractedMemory> = withContext(Dispatchers.IO) {
        runCatching {
            val name = queryDisplayName(uri) ?: "未命名文件"
            val mime = resolver.getType(uri).orEmpty()
            val ext = name.substringAfterLast('.', "").lowercase()
            val dir = File(appContext.filesDir, "memory_imports").apply { mkdirs() }
            val safe = name.replace(Regex("[^\\w.\\-\\u4e00-\\u9fa5]"), "_").take(80)
            val target = File(dir, "${System.currentTimeMillis()}_$safe")
            try {
                resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { out -> input.copyTo(out) }
                } ?: error("无法读取所选文件")
                extractFromFile(target, name, mime, ext)
            } finally {
                target.delete()
            }
        }
    }

    private fun extractFromFile(file: File, name: String, mime: String, ext: String): ExtractedMemory {
        val title = name.substringBeforeLast('.').ifBlank { "记忆" }
        return when {
            ext == "pptx" -> ExtractedMemory(
                title, "pptx", name, extractPptx(file)
            )
            ext == "docx" -> ExtractedMemory(
                title, "docx", name, extractDocx(file)
            )
            ext == "pdf" || mime == "application/pdf" -> ExtractedMemory(
                title, "pdf", name, ""
            )
            isPlainText(ext, mime) -> ExtractedMemory(
                title, "text", name,
                runCatching { file.readText() }.getOrElse { "" }
            )
            else -> throw IllegalArgumentException(
                "暂不支持该格式，请发送文字、TXT/MD/CSV、PDF、PPTX 或 DOCX"
            )
        }
    }

    private fun isPlainText(ext: String, mime: String): Boolean =
        mime.startsWith("text/") ||
            ext in setOf("txt", "md", "markdown", "csv", "json", "log", "xml", "yaml", "yml", "html", "htm")

    private fun extractPptx(file: File): String {
        val slides = LinkedHashMap<Int, StringBuilder>()
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val slide = Regex("ppt/slides/slide(\\d+)\\.xml").matchEntire(entry.name)
                if (slide != null && !entry.isDirectory) {
                    val index = slide.groupValues[1].toIntOrNull() ?: 0
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    val sb = slides.getOrPut(index) { StringBuilder() }
                    appendXmlTexts(xml, sb)
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        val result = slides.toSortedMap().values.joinToString("\n") { it.toString().trim() }
        if (result.isBlank()) throw IllegalArgumentException("PPT 中没有可提取的文字，可能全是图片")
        return result.take(MAX_CHARS)
    }

    private fun extractDocx(file: File): String {
        val sb = StringBuilder()
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml" && !entry.isDirectory) {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    appendXmlTexts(xml, sb)
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        val result = sb.toString().trim()
        if (result.isBlank()) throw IllegalArgumentException("Word 文档中没有可提取的文字")
        return result.take(MAX_CHARS)
    }

    /**
     * 提取 XML 中的文本节点：DrawingML 的 <a:t> 和 WordprocessingML 的 <w:t>，
     * 并把 XML 实体还原成可读字符。
     */
    private fun appendXmlTexts(xml: String, out: StringBuilder) {
        val matches = Regex("<(?:a|w):t(?:\\s[^>]*)?>([\\s\\S]*?)</(?:a|w):t>").findAll(xml)
        matches.forEach { match ->
            val text = decodeXml(match.groupValues[1]).trim()
            if (text.isNotEmpty()) out.append(text).append('\n')
        }
    }

    private fun decodeXml(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()

    private companion object {
        const val MAX_CHARS = 40_000
    }
}
