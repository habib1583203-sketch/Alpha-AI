package com.example.ui.screens.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.MessageEntity
import com.example.model.AppSettings
import com.example.model.AssistantRichPayload
import com.example.model.EmailDraftPayload
import com.example.ui.components.CreatorPhotoCard
import com.example.ui.theme.*
import com.example.util.TtsHelper
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/**
 * Custom crisp two-line menu icon matching minimal luxury chat header aesthetics.
 */
@Composable
fun TwoLineMenuIcon(
    tint: Color = AlphaSoftWhite,
    modifier: Modifier = Modifier.size(22.dp)
) {
    Canvas(modifier = modifier) {
        val strokeWidth = 2.dp.toPx()
        val startX = size.width * 0.14f
        val topEndX = size.width * 0.86f
        val bottomEndX = size.width * 0.64f
        val topY = size.height * 0.36f
        val bottomY = size.height * 0.64f

        drawLine(
            color = tint,
            start = Offset(startX, topY),
            end = Offset(topEndX, topY),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(startX, bottomY),
            end = Offset(bottomEndX, bottomY),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Original minimal geometric Alpha AI emblem (Black + Gold identity).
 */
@Composable
fun AlphaBrandMark(
    sizeDp: Int = 20,
    accentColor: Color = AlphaGold
) {
    Surface(
        modifier = Modifier.size(sizeDp.dp),
        shape = CircleShape,
        color = AlphaCharcoal,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "α",
                color = accentColor,
                fontWeight = FontWeight.Bold,
                fontSize = (sizeDp * 0.56f).sp
            )
        }
    }
}

@Composable
fun ThinkingBubble() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlphaBrandMark(sizeDp = 28)
        Spacer(modifier = Modifier.width(10.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = AlphaCharcoal,
            border = BorderStroke(1.dp, AlphaHairline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = AlphaGold,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Thinking...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaGray,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
fun StreamingBubble(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        AlphaBrandMark(sizeDp = 28)
        Spacer(modifier = Modifier.width(10.dp))
        Surface(
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = 600.dp)
                .padding(end = 20.dp),
            shape = RoundedCornerShape(18.dp),
            color = AlphaCharcoal,
            border = BorderStroke(1.dp, AlphaHairline)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                val cleanStreamingText = text.replace("[CREATOR_PHOTO]", "").trim()
                Text(
                    text = cleanStreamingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaSoftWhite,
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                )
            }
        }
    }
}

@Composable
fun MessageItem(
    message: MessageEntity,
    settings: AppSettings,
    ttsHelper: TtsHelper? = null,
    currentSpeakingId: String? = null,
    onRunCode: ((String, String) -> Unit)? = null,
    onCheckSyntax: ((String, String) -> Unit)? = null,
    onSaveCodeFile: ((String, String) -> Unit)? = null,
    onLaunchEmailDraft: ((EmailDraftPayload) -> Unit)? = null,
    onShareLocalArtifact: ((String, String) -> Unit)? = null,
    onPrefillEditPrompt: ((String) -> Unit)? = null,
    onRegenerate: () -> Unit
) {
    val isUser = message.role == "user"
    val context = LocalContext.current
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val richPayload = remember(message.structuredPayloadJson) {
        AssistantRichPayload.fromJsonString(message.structuredPayloadJson)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isUser) {
            AlphaBrandMark(sizeDp = 28)
            Spacer(modifier = Modifier.width(10.dp))
        }

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(
                    start = if (isUser) 40.dp else 0.dp,
                    end = if (isUser) 0.dp else 16.dp
                ),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 600.dp),
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isUser) 18.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 18.dp
                ),
                color = if (isUser) AlphaCharcoalElevated else AlphaCharcoal,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isUser) AlphaGold.copy(alpha = 0.35f) else AlphaHairline
                )
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    // Display attached image/file if present on user message
                    if (!message.attachmentName.isNullOrBlank()) {
                        val isImage = message.attachmentMimeType?.startsWith("image/") == true
                        val fileExists = !message.attachmentPath.isNullOrBlank() && File(message.attachmentPath).exists()
                        if (isImage && fileExists) {
                            AsyncImage(
                                model = File(message.attachmentPath!!),
                                contentDescription = message.attachmentName,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 200.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        } else {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = AlphaDeepBlack,
                                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.3f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isImage) Icons.Default.Image else Icons.Default.Description,
                                        contentDescription = null,
                                        tint = AlphaGold,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = message.attachmentName,
                                        color = AlphaChampagneGold,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }

                    val displayContent = if (!isUser) {
                        message.content.replace("[CREATOR_PHOTO]", "").trim()
                    } else {
                        message.content
                    }

                    val personalityTag = message.personalityLabel?.takeIf { it.isNotBlank() }
                        ?: richPayload?.activePersonalityBadge?.takeIf { it.isNotBlank() }
                    if (!isUser && !personalityTag.isNullOrBlank()) {
                        PersonalityBadgeChip(label = personalityTag)
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    val showTranslationSection = !isUser &&
                        !message.translatedContent.isNullOrBlank() &&
                        !message.translationTargetLanguage.isNullOrBlank()

                    if (showTranslationSection && !message.detectedLanguage.isNullOrBlank()) {
                        Text(
                            text = "Original (${message.detectedLanguage})",
                            style = MaterialTheme.typography.labelSmall,
                            color = AlphaChampagneGold,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (displayContent.isNotBlank()) {
                        RenderFormattedContent(
                            content = displayContent,
                            isUser = isUser,
                            onRunCode = onRunCode,
                            onCheckSyntax = onCheckSyntax,
                            onSaveCodeFile = onSaveCodeFile
                        )
                    }

                    if (!isUser && !message.generatedImagePath.isNullOrBlank()) {
                        AiGeneratedImageCard(
                            imagePath = message.generatedImagePath,
                            promptNote = message.generatedImagePrompt,
                            onEditImage = {
                                onPrefillEditPrompt?.invoke("Edit this image: ")
                            },
                            onShareImage = {
                                val lowerPath = message.generatedImagePath.lowercase()
                                val shareMime = when {
                                    lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg") -> "image/jpeg"
                                    lowerPath.endsWith(".webp") -> "image/webp"
                                    else -> "image/png"
                                }
                                onShareLocalArtifact?.invoke(message.generatedImagePath, shareMime)
                            }
                        )
                    }

                    if (!isUser && richPayload != null) {
                        if (richPayload.realPhotos.isNotEmpty()) {
                            AuthenticPhotoResultsSection(photos = richPayload.realPhotos)
                        }
                        richPayload.emailDraft?.let { draft ->
                            EmailDraftCard(
                                draft = draft,
                                onOpenEmailClient = { selectedDraft ->
                                    onLaunchEmailDraft?.invoke(selectedDraft)
                                }
                            )
                        }
                        richPayload.documentArtifact?.let { doc ->
                            DocumentArtifactCard(
                                doc = doc,
                                onShareFile = { path, mime ->
                                    onShareLocalArtifact?.invoke(path, mime)
                                }
                            )
                        }
                        richPayload.projectWorkspace?.let { workspace ->
                            ProjectWorkspaceCard(
                                workspace = workspace,
                                onShareFile = { path, mime ->
                                    onShareLocalArtifact?.invoke(path, mime)
                                }
                            )
                        }
                        richPayload.htmlPreview?.let { html ->
                            HtmlPreviewActionCard(preview = html)
                        }
                    }

                    // Render official Creator Photo Card only when requested
                    if (!isUser && (message.hasCreatorPhoto || message.content.contains("[CREATOR_PHOTO]"))) {
                        if (displayContent.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                        }
                        val asksAge = message.content.contains("age", ignoreCase = true) ||
                            message.content.contains("old", ignoreCase = true) ||
                            message.content.contains("umr", ignoreCase = true)
                        CreatorPhotoCard(showAge = asksAge)
                    }

                    if (showTranslationSection) {
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = AlphaHairline)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Translation (${message.translationTargetLanguage})",
                            style = MaterialTheme.typography.labelSmall,
                            color = AlphaGold,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        RenderFormattedContent(message.translatedContent.orEmpty(), isUser = false)
                    } else if (!isUser && settings.alwaysShowTranslation &&
                        !message.translationTargetLanguage.isNullOrBlank() &&
                        message.translatedContent == null
                    ) {
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = AlphaHairline)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Translation (${message.translationTargetLanguage}) unavailable while offline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaGray,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            if (!isUser) {
                Row(
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = timeFormat.format(Date(message.timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = AlphaGray.copy(alpha = 0.75f),
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    if (ttsHelper != null) {
                        val isThisSpeaking = currentSpeakingId == message.id
                        IconButton(
                            onClick = {
                                if (isThisSpeaking) {
                                    ttsHelper.stop()
                                } else {
                                    ttsHelper.speak(
                                        text = message.content,
                                        id = message.id,
                                        languageCode = message.detectedLanguage ?: settings.speechLanguageCode
                                    )
                                }
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = if (isThisSpeaking) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.VolumeMute,
                                contentDescription = "Speak Response Aloud",
                                tint = if (isThisSpeaking) AlphaGold else AlphaGray,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                    }
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("Alpha AI Response", message.content)
                            clipboard.setPrimaryClip(clip)
                            Toast.makeText(context, "Copied response", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy Response",
                            tint = AlphaGray,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                    IconButton(
                        onClick = onRegenerate,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Regenerate Response",
                            tint = AlphaGray,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

sealed interface MarkdownBlock {
    data class Code(val lang: String, val code: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Text(val content: String) : MarkdownBlock
}

fun parseMarkdownBlocks(content: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val codeParts = content.split("```")

    for (i in codeParts.indices) {
        val part = codeParts[i]
        if (i % 2 == 1) {
            val lines = part.trim().lines()
            val firstLine = lines.firstOrNull()?.trim() ?: ""
            val lang = if (firstLine.isNotEmpty() && firstLine.all { it.isLetterOrDigit() }) firstLine else "code"
            val codeBody = if (firstLine.isNotEmpty() && firstLine.all { it.isLetterOrDigit() }) {
                lines.drop(1).joinToString("\n")
            } else {
                part
            }
            blocks.add(MarkdownBlock.Code(lang = lang, code = codeBody.trim()))
        } else {
            blocks.addAll(parseTablesFromText(part))
        }
    }
    return blocks
}

fun parseTablesFromText(text: String): List<MarkdownBlock> {
    val result = mutableListOf<MarkdownBlock>()
    val lines = text.lines()
    var lineIdx = 0
    val textBuffer = StringBuilder()

    while (lineIdx < lines.size) {
        val line = lines[lineIdx]
        val trimmed = line.trim()

        val isTableHeader = trimmed.contains("|") &&
            lineIdx + 1 < lines.size &&
            isSeparatorLine(lines[lineIdx + 1].trim())

        if (isTableHeader) {
            if (textBuffer.isNotBlank()) {
                result.add(MarkdownBlock.Text(textBuffer.toString().trim()))
                textBuffer.clear()
            }

            val headers = parseTableRow(trimmed)
            lineIdx += 2

            val rows = mutableListOf<List<String>>()
            while (lineIdx < lines.size && lines[lineIdx].trim().contains("|")) {
                val rowLine = lines[lineIdx].trim()
                if (isSeparatorLine(rowLine)) {
                    lineIdx++
                    continue
                }
                val rowCells = parseTableRow(rowLine)
                if (rowCells.isNotEmpty()) {
                    rows.add(rowCells)
                }
                lineIdx++
            }

            if (headers.isNotEmpty() && rows.isNotEmpty()) {
                result.add(MarkdownBlock.Table(headers, rows))
            }
        } else {
            textBuffer.append(line).append("\n")
            lineIdx++
        }
    }

    if (textBuffer.isNotBlank()) {
        result.add(MarkdownBlock.Text(textBuffer.toString().trim()))
    }

    return result
}

fun isSeparatorLine(line: String): Boolean {
    if (!line.contains("|")) return false
    val cleaned = line.replace("|", "").replace("-", "").replace(":", "").replace(" ", "")
    return cleaned.isEmpty() && line.contains("-")
}

fun parseTableRow(line: String): List<String> {
    var raw = line.trim()
    if (raw.startsWith("|")) raw = raw.substring(1)
    if (raw.endsWith("|")) raw = raw.substring(0, raw.length - 1)
    return raw.split("|").map { it.trim() }
}

@Composable
fun RenderFormattedContent(
    content: String,
    isUser: Boolean,
    onRunCode: ((String, String) -> Unit)? = null,
    onCheckSyntax: ((String, String) -> Unit)? = null,
    onSaveCodeFile: ((String, String) -> Unit)? = null
) {
    val blocks = remember(content) { parseMarkdownBlocks(content) }
    val context = LocalContext.current
    val runnableLanguages = remember {
        setOf(
            "python", "py", "javascript", "js", "node", "typescript", "ts", "tsx",
            "java", "kotlin", "kt", "kts", "html", "htm", "css",
            "c", "cpp", "csharp", "cs", "php", "go", "golang", "rust", "rs",
            "sql", "dart", "swift"
        )
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Code -> {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = AlphaDeepBlack,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = block.lang.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaChampagneGold,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (!isUser && onCheckSyntax != null && block.lang.lowercase() in runnableLanguages) {
                                        TextButton(
                                            onClick = { onCheckSyntax(block.lang, block.code) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("syntax_check_button"),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.FactCheck,
                                                contentDescription = "Check Syntax",
                                                tint = AlphaChampagneGold,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text("Syntax", color = AlphaChampagneGold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    if (!isUser && onSaveCodeFile != null && block.lang.lowercase() in runnableLanguages) {
                                        TextButton(
                                            onClick = { onSaveCodeFile(block.lang, block.code) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("save_code_button"),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.SaveAlt,
                                                contentDescription = "Save to Workspace",
                                                tint = AlphaSoftWhite,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text("Save", color = AlphaSoftWhite, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                        }
                                    }
                                    if (!isUser && onRunCode != null && block.lang.lowercase() in runnableLanguages) {
                                        TextButton(
                                            onClick = { onRunCode(block.lang, block.code) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("run_code_button"),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Run in Sandbox",
                                                tint = AlphaGold,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Run", color = AlphaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            val clip = ClipData.newPlainText("Code", block.code)
                                            clipboard.setPrimaryClip(clip)
                                            Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ContentCopy,
                                            contentDescription = "Copy Code",
                                            tint = AlphaGray,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = block.code,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = AlphaSoftWhite,
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                }
                is MarkdownBlock.Table -> {
                    MarkdownTable(headers = block.headers, rows = block.rows)
                }
                is MarkdownBlock.Text -> {
                    RenderTextBlock(block.content)
                }
            }
        }
    }
}

@Composable
fun MarkdownTable(headers: List<String>, rows: List<List<String>>) {
    var isCardView by remember { mutableStateOf(true) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = RoundedCornerShape(10.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, AlphaHairline)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "DATA TABLE (${rows.size} rows)",
                    style = MaterialTheme.typography.labelSmall,
                    color = AlphaChampagneGold,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AlphaCharcoalElevated)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (isCardView) AlphaGold else Color.Transparent,
                        modifier = Modifier.clickable { isCardView = true }
                    ) {
                        Text(
                            text = "Card View",
                            fontSize = 10.sp,
                            fontWeight = if (isCardView) FontWeight.Bold else FontWeight.Normal,
                            color = if (isCardView) AlphaDeepBlack else AlphaGray,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (!isCardView) AlphaGold else Color.Transparent,
                        modifier = Modifier.clickable { isCardView = false }
                    ) {
                        Text(
                            text = "Table View",
                            fontSize = 10.sp,
                            fontWeight = if (!isCardView) FontWeight.Bold else FontWeight.Normal,
                            color = if (!isCardView) AlphaDeepBlack else AlphaGray,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (isCardView) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rows.forEach { rowCells ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = AlphaCharcoal,
                            border = BorderStroke(1.dp, AlphaHairline)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                val title = rowCells.getOrNull(0) ?: ""
                                val status = rowCells.getOrNull(1) ?: ""
                                val details = rowCells.drop(2)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = AlphaSoftWhite,
                                        fontSize = 13.sp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 6.dp)
                                    )

                                    if (status.isNotBlank()) {
                                        val isSuccessStatus = status.contains("working", ignoreCase = true) ||
                                            status.contains("active", ignoreCase = true) ||
                                            status.contains("done", ignoreCase = true) ||
                                            status.contains("complete", ignoreCase = true) ||
                                            status.contains("success", ignoreCase = true)

                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isSuccessStatus) AlphaSuccess.copy(alpha = 0.16f) else AlphaGold.copy(alpha = 0.16f),
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSuccessStatus) AlphaSuccess else AlphaGold
                                            )
                                        ) {
                                            Text(
                                                text = status,
                                                color = if (isSuccessStatus) AlphaSuccess else AlphaChampagneGold,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }

                                if (details.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    details.forEachIndexed { idx, detailText ->
                                        if (detailText.isNotBlank()) {
                                            val headerLabel = headers.getOrNull(idx + 2)
                                            if (!headerLabel.isNullOrBlank() && details.size > 1) {
                                                Text(
                                                    text = headerLabel.uppercase(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = AlphaChampagneGold,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                            }
                                            Text(
                                                text = detailText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AlphaGray,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                            if (idx < details.size - 1) {
                                                Spacer(modifier = Modifier.height(4.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .background(AlphaCharcoalElevated, RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            headers.forEachIndexed { i, header ->
                                val minColWidth = when {
                                    header.contains("status", ignoreCase = true) -> 90.dp
                                    i == 0 -> 130.dp
                                    else -> 150.dp
                                }
                                Box(
                                    modifier = Modifier
                                        .widthIn(min = minColWidth)
                                        .padding(horizontal = 6.dp)
                                ) {
                                    Text(
                                        text = header,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AlphaChampagneGold,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = AlphaHairline, thickness = 1.dp)

                        rows.forEachIndexed { rowIndex, rowCells ->
                            Row(
                                modifier = Modifier
                                    .background(if (rowIndex % 2 == 1) AlphaCharcoal.copy(alpha = 0.6f) else Color.Transparent)
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                headers.indices.forEach { i ->
                                    val cell = rowCells.getOrNull(i) ?: ""
                                    val header = headers.getOrNull(i) ?: ""
                                    val minColWidth = when {
                                        header.contains("status", ignoreCase = true) -> 90.dp
                                        i == 0 -> 130.dp
                                        else -> 150.dp
                                    }
                                    Box(
                                        modifier = Modifier
                                            .widthIn(min = minColWidth)
                                            .padding(horizontal = 6.dp)
                                    ) {
                                        if (header.contains("status", ignoreCase = true) && cell.isNotBlank()) {
                                            val isSuccess = cell.contains("working", ignoreCase = true) ||
                                                cell.contains("active", ignoreCase = true) ||
                                                cell.contains("done", ignoreCase = true)
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isSuccess) AlphaSuccess.copy(alpha = 0.2f) else AlphaGold.copy(alpha = 0.2f)
                                            ) {
                                                Text(
                                                    text = cell,
                                                    color = if (isSuccess) AlphaSuccess else AlphaChampagneGold,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    softWrap = false
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = cell,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AlphaSoftWhite,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                }
                            }
                            if (rowIndex < rows.size - 1) {
                                HorizontalDivider(color = AlphaHairline.copy(alpha = 0.5f), thickness = 0.5.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RenderTextBlock(text: String) {
    val lines = text.lines()
    Column {
        lines.forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("### ") -> {
                    Text(
                        text = trimmed.removePrefix("### ").trim(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = AlphaSoftWhite,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                    )
                }
                trimmed.startsWith("## ") -> {
                    Text(
                        text = trimmed.removePrefix("## ").trim(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaChampagneGold,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                    )
                }
                trimmed.startsWith("# ") -> {
                    Text(
                        text = trimmed.removePrefix("# ").trim(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = AlphaSoftWhite,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp)
                    )
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            color = AlphaGold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Text(
                            text = rememberLinkedText(trimmed.replaceFirst(Regex("^[-*•]\\s+"), "")),
                            style = MaterialTheme.typography.bodyMedium,
                            color = AlphaSoftWhite,
                            lineHeight = 22.sp,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                trimmed.isNotBlank() -> {
                    Text(
                        text = rememberLinkedText(trimmed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AlphaSoftWhite,
                        lineHeight = 22.sp,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberLinkedText(raw: String): androidx.compose.ui.text.AnnotatedString {
    return remember(raw) {
        val linkRegex = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)|(https?://[^\\s)]+)")
        buildAnnotatedString {
            var lastIdx = 0
            for (match in linkRegex.findAll(raw)) {
                if (match.range.first > lastIdx) {
                    append(raw.substring(lastIdx, match.range.first))
                }
                val label = match.groupValues[1].ifBlank { match.groupValues[3] }
                val url = match.groupValues[2].ifBlank { match.groupValues[3] }
                withLink(
                    LinkAnnotation.Url(
                        url = url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = AlphaGold,
                                textDecoration = TextDecoration.Underline,
                                fontWeight = FontWeight.Medium
                            )
                        )
                    )
                ) {
                    append(label)
                }
                lastIdx = match.range.last + 1
            }
            if (lastIdx < raw.length) {
                append(raw.substring(lastIdx))
            }
        }
    }
}
