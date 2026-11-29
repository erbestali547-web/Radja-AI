package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightDeep
import com.example.ui.theme.SoftLavender

private sealed interface MarkdownBlock {
    data class TextParagraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    onCopiedCode: () -> Unit = {}
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val clipboard = LocalClipboardManager.current

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.CodeBlock -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MidnightDeep,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = block.language.ifBlank { "code" }.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SoftLavender
                                    )
                                    TextButton(
                                        onClick = {
                                            clipboard.setText(AnnotatedString(block.code))
                                            onCopiedCode()
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = "Copier le code",
                                            tint = SoftLavender,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Copier",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SoftLavender
                                        )
                                    }
                                }
                                Text(
                                    text = block.code,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = Color(0xFFE2E8F0),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                                )
                            }
                        }
                    }

                    is MarkdownBlock.TextParagraph -> {
                        val lines = block.text.split("\n")
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            lines.forEach { line ->
                                val trimmed = line.trimStart()
                                when {
                                    trimmed.startsWith("### ") -> {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = formatInlineStyles(trimmed.removePrefix("### "), textColor),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = textColor
                                        )
                                    }
                                    trimmed.startsWith("## ") -> {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = formatInlineStyles(trimmed.removePrefix("## "), textColor),
                                            style = MaterialTheme.typography.titleMedium,
                                            color = textColor
                                        )
                                    }
                                    trimmed.startsWith("# ") -> {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = formatInlineStyles(trimmed.removePrefix("# "), textColor),
                                            style = MaterialTheme.typography.titleLarge,
                                            color = textColor
                                        )
                                    }
                                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                                        val bulletBody = trimmed.drop(2)
                                        Row(modifier = Modifier.fillMaxWidth()) {
                                            Text(
                                                text = "•",
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(end = 8.dp)
                                            )
                                            Text(
                                                text = formatInlineStyles(bulletBody, textColor),
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = textColor
                                            )
                                        }
                                    }
                                    else -> {
                                        Text(
                                            text = formatInlineStyles(line, textColor),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = textColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun parseMarkdownBlocks(input: String): List<MarkdownBlock> {
    val result = mutableListOf<MarkdownBlock>()
    val lines = input.split("\n")
    val textBuffer = StringBuilder()
    val codeBuffer = StringBuilder()
    var inCode = false
    var codeLang = ""

    fun flushText() {
        val text = textBuffer.toString().trim()
        if (text.isNotEmpty()) {
            result.add(MarkdownBlock.TextParagraph(text))
        }
        textBuffer.clear()
    }

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            if (!inCode) {
                flushText()
                inCode = true
                codeLang = trimmed.removePrefix("```").trim()
                codeBuffer.clear()
            } else {
                result.add(
                    MarkdownBlock.CodeBlock(
                        language = codeLang,
                        code = codeBuffer.toString().trimEnd()
                    )
                )
                inCode = false
                codeLang = ""
                codeBuffer.clear()
            }
        } else if (inCode) {
            codeBuffer.appendLine(line)
        } else {
            textBuffer.appendLine(line)
        }
    }

    if (inCode && codeBuffer.isNotEmpty()) {
        result.add(MarkdownBlock.CodeBlock(language = codeLang, code = codeBuffer.toString().trimEnd()))
    } else {
        flushText()
    }

    return result
}

private fun formatInlineStyles(text: String, baseColor: Color): AnnotatedString {
    return buildAnnotatedString {
        var idx = 0
        while (idx < text.length) {
            if (text.startsWith("**", idx)) {
                val end = text.indexOf("**", idx + 2)
                if (end != -1) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = baseColor)) {
                        append(text.substring(idx + 2, end))
                    }
                    idx = end + 2
                    continue
                }
            }
            if (text[idx] == '`') {
                val end = text.indexOf('`', idx + 1)
                if (end != -1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.5.sp,
                            background = baseColor.copy(alpha = 0.12f)
                        )
                    ) {
                        append(text.substring(idx + 1, end))
                    }
                    idx = end + 1
                    continue
                }
            }
            append(text[idx])
            idx++
        }
    }
}
