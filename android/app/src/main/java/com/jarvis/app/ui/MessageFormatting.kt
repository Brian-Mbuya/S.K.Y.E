package com.jarvis.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/** A small, inert Markdown subset: never executes HTML or loads remote content. */
fun formatMessage(text: String): AnnotatedString = buildAnnotatedString {
    val lines = text.lines()
    lines.forEachIndexed { index, line ->
        val heading = Regex("^#{1,6}\\s+").find(line)
        val content = if (heading == null) line else line.substring(heading.range.last + 1)
        val start = length
        var cursor = 0
        Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`").findAll(content).forEach { match ->
            append(content.substring(cursor, match.range.first))
            if (match.groups[1] != null) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(match.groupValues[1]) }
            } else {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(match.groupValues[2]) }
            }
            cursor = match.range.last + 1
        }
        append(content.substring(cursor))
        if (heading != null) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
        if (index < lines.lastIndex) append("\n")
    }
}
