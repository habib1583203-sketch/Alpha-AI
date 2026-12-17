package com.example.ui.screens.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.example.model.DocumentArtifactPayload
import com.example.model.EmailDraftPayload
import com.example.model.HtmlPreviewPayload
import com.example.model.ProjectWorkspacePayload
import com.example.model.RealPhotoSearchResult
import com.example.ui.theme.*
import java.io.File

@Composable
fun PersonalityBadgeChip(label: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AlphaGold.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.45f)),
        modifier = Modifier.testTag("personality_badge")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = AlphaGold,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                color = AlphaChampagneGold,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun AiGeneratedImageCard(
    imagePath: String,
    promptNote: String?,
    onEditImage: () -> Unit,
    onShareImage: () -> Unit
) {
    val file = remember(imagePath) { File(imagePath) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("ai_generated_image_card"),
        shape = RoundedCornerShape(14.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = AlphaGold.copy(alpha = 0.18f)
                ) {
                    Text(
                        text = "AI-GENERATED IMAGE",
                        color = AlphaGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = "Creative Studio",
                    color = AlphaGray,
                    fontSize = 11.sp
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (file.exists()) {
                AsyncImage(
                    model = file,
                    contentDescription = promptNote ?: "AI-generated image",
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 300.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Text(
                    text = "Generated image file could not be loaded from local storage.",
                    color = AlphaGray,
                    fontSize = 12.sp
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onEditImage,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("edit_generated_image_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaGold)
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Edit Image", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onShareImage,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("share_generated_image_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AlphaHairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaSoftWhite)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save / Share", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
fun AuthenticPhotoResultsSection(photos: List<RealPhotoSearchResult>) {
    if (photos.isEmpty()) return
    val uriHandler = LocalUriHandler.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("real_photo_results_section")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.PhotoCamera,
                contentDescription = null,
                tint = AlphaSuccess,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "AUTHENTIC PHOTOGRAPHS • WIKIMEDIA COMMONS",
                color = AlphaSuccess,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            photos.forEach { photo ->
                Surface(
                    modifier = Modifier
                        .width(210.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            if (photo.pageUrl.startsWith("https://")) {
                                runCatching { uriHandler.openUri(photo.pageUrl) }
                            }
                        },
                    color = AlphaDeepBlack,
                    border = BorderStroke(1.dp, AlphaSuccess.copy(alpha = 0.45f))
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        AsyncImage(
                            model = photo.thumbnailUrl,
                            contentDescription = photo.title,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = photo.title,
                            color = AlphaSoftWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${photo.artist} • ${photo.license}",
                            color = AlphaGray,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open source",
                                tint = AlphaGold,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "View Original Source",
                                color = AlphaGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EmailDraftCard(
    draft: EmailDraftPayload,
    onOpenEmailClient: (EmailDraftPayload) -> Unit
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("email_draft_card"),
        shape = RoundedCornerShape(12.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Email, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("EMAIL DRAFT READY", color = AlphaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            if (draft.to.isNotBlank()) {
                Text("To: ${draft.to}", color = AlphaChampagneGold, fontSize = 12.sp)
            }
            Text("Subject: ${draft.subject}", color = AlphaSoftWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onOpenEmailClient(draft) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("open_email_app_button"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack)
                ) {
                    Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Email App", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Email Draft", "Subject: ${draft.subject}\n\n${draft.body}"))
                        Toast.makeText(context, "Email draft copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AlphaHairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaSoftWhite)
                ) {
                    Text("Copy", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun DocumentArtifactCard(
    doc: DocumentArtifactPayload,
    onShareFile: (String, String) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("document_artifact_card"),
        shape = RoundedCornerShape(12.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Description, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${doc.formatLabel.uppercase()} • ${doc.fileName}",
                    color = AlphaChampagneGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(doc.title, color = AlphaSoftWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Button(
                onClick = { onShareFile(doc.localPath, doc.mimeType) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("share_document_button"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Export / Share Document", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun ProjectWorkspaceCard(
    workspace: ProjectWorkspacePayload,
    onShareFile: (String, String) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("project_workspace_card"),
        shape = RoundedCornerShape(12.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.FolderZip, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${workspace.projectName} (${workspace.rootLanguage} • ${workspace.files.size} files)",
                    color = AlphaGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            workspace.files.take(6).forEach { fileSpec ->
                Text(
                    text = "• ${fileSpec.relativePath} (${fileSpec.language})",
                    color = AlphaSoftWhite,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!workspace.zipExportPath.isNullOrBlank()) {
                Button(
                    onClick = { onShareFile(workspace.zipExportPath, "application/zip") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("share_project_zip_button"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack)
                ) {
                    Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export Project ZIP", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun HtmlPreviewActionCard(preview: HtmlPreviewPayload) {
    var showPreviewDialog by remember { mutableStateOf(false) }

    OutlinedButton(
        onClick = { showPreviewDialog = true },
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .heightIn(min = 48.dp)
            .testTag("open_html_preview_button"),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaGold)
    ) {
        Icon(Icons.Default.Web, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text("Open Interactive HTML/CSS Preview", fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }

    if (showPreviewDialog) {
        AlertDialog(
            onDismissRequest = { showPreviewDialog = false },
            containerColor = AlphaCharcoal,
            title = {
                Text(preview.title, color = AlphaSoftWhite, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            },
            text = {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = AlphaSoftWhite
                ) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = false
                                settings.allowFileAccess = false
                                loadDataWithBaseURL(null, preview.htmlDocument, "text/html", "UTF-8", null)
                            }
                        },
                        update = { webView ->
                            webView.loadDataWithBaseURL(null, preview.htmlDocument, "text/html", "UTF-8", null)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showPreviewDialog = false }) {
                    Text("Close Preview", color = AlphaGold, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}
