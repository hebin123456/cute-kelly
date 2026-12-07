package com.quitkelly.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 轻量 Markdown 渲染：支持标题、引用、分割线、有序/无序列表、围栏代码块，
 * 行内支持 **加粗**、*斜体*、`代码`、[链接](url)，以及 LaTeX 公式
 * （行内 \(...\) / $...$，块级 \[...\] / $$...$$），公式会转成 Unicode
 * 符号并用上下标样式呈现，避免原始反斜杠命令裸奔。
 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val bodySize = MaterialTheme.typography.bodyMedium.fontSize

    val normalStyles = stylesFor(SpanStyle(color = onSurface, fontSize = bodySize), codeBg)
    val headingStyles = stylesFor(
        SpanStyle(color = primary, fontSize = bodySize * 1.12f, fontWeight = FontWeight.Bold), codeBg
    )
    val quoteStyles = stylesFor(
        SpanStyle(color = onSurfaceVariant, fontSize = bodySize * 0.94f), codeBg
    )

    val lines = text.lines()
    Column(modifier = modifier) {
        var inCode = false
        val codeBuffer = StringBuilder()
        for (rawLine in lines) {
            val line = rawLine.trimEnd()
            val trimmed = line.trim()

            // 围栏代码块 ```
            if (trimmed.startsWith("```")) {
                if (inCode) {
                    CodeBlock(codeBuffer.toString())
                    codeBuffer.clear()
                    inCode = false
                } else {
                    inCode = true
                }
                continue
            }
            if (inCode) {
                codeBuffer.append(rawLine).append('\n')
                continue
            }

            when {
                line.isBlank() -> Spacer(Modifier.height(6.dp))

                trimmed.startsWith("### ") -> Text(
                    text = inlineAnnotated(trimmed.removePrefix("### "), headingStyles),
                    style = MaterialTheme.typography.titleSmall,
                    color = primary,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                )

                trimmed.startsWith("## ") -> Text(
                    text = inlineAnnotated(trimmed.removePrefix("## "), headingStyles),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primary,
                    modifier = Modifier.padding(top = 8.dp, bottom = 3.dp)
                )

                trimmed.startsWith("# ") -> Text(
                    text = inlineAnnotated(trimmed.removePrefix("# "), headingStyles),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )

                trimmed.startsWith("> ") -> Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                ) {
                    Text(
                        text = inlineAnnotated(trimmed.removePrefix("> "), quoteStyles),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                trimmed == "---" || trimmed == "***" -> HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                )

                // 块级公式 \[ ... \] 或 $$ ... $$
                (trimmed.startsWith("\\[") && trimmed.endsWith("\\]")) ||
                        (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length > 4) -> {
                    val inner = if (trimmed.startsWith("\\[")) {
                        trimmed.removePrefix("\\[").removeSuffix("\\]")
                    } else {
                        trimmed.trim('$')
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = latexAnnotated(inner, normalStyles),
                            style = MaterialTheme.typography.bodyLarge,
                            color = onSurface
                        )
                    }
                }

                // 无序列表 - / * / •
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                ) {
                    Text("•", color = primary, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = inlineAnnotated(trimmed.drop(2), normalStyles),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                        lineHeight = 22.sp
                    )
                }

                // 有序列表 1. / 1)
                ORDERED_RE.containsMatchIn(trimmed) -> {
                    val match = ORDERED_RE.find(trimmed)!!
                    val marker = match.value.trim()
                    val content = trimmed.substring(match.value.length)
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(marker, color = primary, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = inlineAnnotated(content, normalStyles),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                            lineHeight = 22.sp
                        )
                    }
                }

                else -> Text(
                    text = inlineAnnotated(trimmed, normalStyles),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 2.dp),
                    lineHeight = 22.sp
                )
            }
        }
        if (inCode && codeBuffer.isNotBlank()) CodeBlock(codeBuffer.toString())
    }
}

@Composable
private fun CodeBlock(code: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        Text(
            text = code.trimEnd(),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp)
        )
    }
}

private val ORDERED_RE = Regex("^\\d+[.)]\\s+")

private data class InlineStyles(
    val base: SpanStyle,
    val code: SpanStyle,
    val sup: SpanStyle,
    val sub: SpanStyle
)

private fun stylesFor(base: SpanStyle, codeBg: Color) = InlineStyles(
    base = base,
    code = SpanStyle(
        fontFamily = FontFamily.Monospace,
        background = codeBg,
        color = base.color,
        fontSize = base.fontSize * 0.94f
    ),
    sup = base.copy(fontSize = base.fontSize * 0.72f, baselineShift = BaselineShift.Superscript),
    sub = base.copy(fontSize = base.fontSize * 0.72f, baselineShift = BaselineShift.Subscript)
)

/** 行内解析：加粗、斜体、行内代码、链接、行内 LaTeX 公式。 */
private fun inlineAnnotated(text: String, styles: InlineStyles): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(inlineAnnotated(text.substring(i + 2, end), styles))
                    }
                    i = end + 2
                } else {
                    append("**"); i += 2
                }
            }

            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(styles.code) { append(text.substring(i + 1, end)) }
                    i = end + 1
                } else {
                    append('`'); i++
                }
            }

            text.startsWith("\\(", i) -> {
                val end = text.indexOf("\\)", i + 2)
                if (end > i + 2) {
                    append(latexAnnotated(text.substring(i + 2, end), styles))
                    i = end + 2
                } else {
                    append("\\("); i += 2
                }
            }

            text[i] == '$' -> {
                val end = text.indexOf('$', i + 1)
                if (end > i + 1) {
                    append(latexAnnotated(text.substring(i + 1, end), styles))
                    i = end + 1
                } else {
                    append('$'); i++
                }
            }

            text[i] == '*' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) {
                        append(inlineAnnotated(text.substring(i + 1, end), styles))
                    }
                    i = end + 1
                } else {
                    append('*'); i++
                }
            }

            // [文字](链接)
            text[i] == '[' -> {
                val mid = text.indexOf("](", i + 1)
                val end = if (mid > i) text.indexOf(')', mid + 2) else -1
                if (mid > i && end > mid) {
                    val label = text.substring(i + 1, mid)
                    val url = text.substring(mid + 2, end)
                    pushStringAnnotation(TAG_URL, url)
                    withStyle(SpanStyle(color = Color(0xFF4F8DF7), textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)) {
                        append(label)
                    }
                    pop()
                    i = end + 1
                } else {
                    append('['); i++
                }
            }

            else -> {
                append(text[i])
                i++
            }
        }
    }
}

private const val TAG_URL = "URL"

private val LATEX_SYMBOLS = mapOf(
    "times" to "×", "cdot" to "·", "approx" to "≈", "div" to "÷", "pm" to "±", "mp" to "∓",
    "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
    "equiv" to "≡", "propto" to "∝", "ll" to "≪", "gg" to "≫",
    "pi" to "π", "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
    "epsilon" to "ε", "theta" to "θ", "lambda" to "λ", "mu" to "μ", "nu" to "ν",
    "xi" to "ξ", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "phi" to "φ", "chi" to "χ",
    "psi" to "ψ", "omega" to "ω", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
    "Sigma" to "Σ", "Phi" to "Φ", "Omega" to "Ω", "infty" to "∞",
    "sum" to "∑", "prod" to "∏", "int" to "∫", "sqrt" to "√", "angle" to "∠",
    "perp" to "⊥", "circ" to "°", "rightarrow" to "→", "to" to "→", "leftarrow" to "←",
    "Rightarrow" to "⇒", "Leftarrow" to "⇐", "leftrightarrow" to "↔",
    "in" to "∈", "notin" to "∉", "subset" to "⊂", "supset" to "⊃",
    "cup" to "∪", "cap" to "∩", "forall" to "∀", "exists" to "∃",
    "land" to "∧", "lor" to "∨", "neg" to "¬", "left" to "", "right" to "",
    "quad" to "  ", "qquad" to "    "
)

/** 把 LaTeX 片段转成带上下标样式的 AnnotatedString。 */
private fun latexAnnotated(latex: String, styles: InlineStyles): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < latex.length) {
        when {
            latex[i] == '\\' -> {
                val nameStart = i + 1
                var nameEnd = nameStart
                while (nameEnd < latex.length && latex[nameEnd].isLetter()) nameEnd++
                if (nameEnd > nameStart) {
                    val cmd = latex.substring(nameStart, nameEnd)
                    when (cmd) {
                        "text", "mathrm", "mathbf", "operatorname", "mbox" -> {
                            val (content, next) = extractBraced(latex, nameEnd)
                            append(content)
                            i = next
                        }
                        "frac" -> {
                            val (num, p1) = extractBraced(latex, nameEnd)
                            val (den, p2) = extractBraced(latex, p1)
                            append(num); append("/"); append(den)
                            i = p2
                        }
                        else -> {
                            append(LATEX_SYMBOLS[cmd] ?: cmd)
                            i = nameEnd
                        }
                    }
                } else if (nameEnd < latex.length) {
                    // 转义符号 \% \{ \} \$ \_ \& 及换行 \\
                    when (latex[nameEnd]) {
                        '\\' -> append('\n')
                        else -> append(latex[nameEnd])
                    }
                    i = nameEnd + 1
                } else {
                    append('\\'); i++
                }
            }

            latex[i] == '^' || latex[i] == '_' -> {
                val isSup = latex[i] == '^'
                var j = i + 1
                val content: String
                if (j < latex.length && latex[j] == '{') {
                    val (c, next) = extractBraced(latex, j)
                    content = c
                    j = next
                } else if (j < latex.length) {
                    content = latex[j].toString()
                    j += 1
                } else {
                    append(latex[i]); i++; continue
                }
                withStyle(if (isSup) styles.sup else styles.sub) {
                    append(latexAnnotated(content, styles))
                }
                i = j
            }

            latex[i] == '{' || latex[i] == '}' -> i++

            else -> {
                append(latex[i])
                i++
            }
        }
    }
}

/** 从 s[start] 处的 {..} 提取内容，返回 (内容, 结束符后一位)。 */
private fun extractBraced(s: String, start: Int): Pair<String, Int> {
    if (start >= s.length || s[start] != '{') return "" to start
    var depth = 1
    var i = start + 1
    while (i < s.length && depth > 0) {
        if (s[i] == '{') depth++
        else if (s[i] == '}') {
            depth--
            if (depth == 0) break
        }
        i++
    }
    return s.substring(start + 1, i) to (i + 1).coerceAtMost(s.length)
}

@Composable
fun MessageBanner(
    text: String,
    isError: Boolean = true,
    onDismiss: (() -> Unit)? = null
) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    Surface(
        color = container,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = content,
                modifier = Modifier.weight(1f)
            )
            if (onDismiss != null) {
                TextButton(onClick = onDismiss) {
                    Text("知道了")
                }
            }
        }
    }
}
