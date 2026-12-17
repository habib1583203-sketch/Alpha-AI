package com.example.ui.screens.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.AttachmentEntity
import com.example.data.local.WorkspaceFileEntity
import com.example.ui.theme.*
import com.example.util.AttachmentHelper
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagesFilesScreen(
    attachments: List<AttachmentEntity>,
    onOpenConversation: (String) -> Unit,
    onDeleteAttachment: (String) -> Unit,
    onBack: () -> Unit,
    workspaceFiles: List<WorkspaceFileEntity> = emptyList(),
    onShareLocalArtifact: (String, String) -> Unit = { _, _ -> },
    onDeleteWorkspaceFile: (String) -> Unit = {},
    onOrganizeFiles: () -> Unit = {}
) {
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy • HH:mm", Locale.getDefault()) }
    var selectedTabIndex by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = "Images & Files",
                            fontWeight = FontWeight.Bold,
                            color = AlphaSoftWhite
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = AlphaSoftWhite
                            )
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = onOrganizeFiles,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoFixHigh,
                                contentDescription = "Organize Files",
                                tint = AlphaGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Organize", color = AlphaGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
                )
                TabRow(
                    selectedTabIndex = selectedTabIndex,
                    containerColor = AlphaDeepBlack,
                    contentColor = AlphaGold
                ) {
                    Tab(
                        selected = selectedTabIndex == 0,
                        onClick = { selectedTabIndex = 0 },
                        text = {
                            Text(
                                "Attachments (${attachments.size})",
                                color = if (selectedTabIndex == 0) AlphaGold else AlphaGray,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    )
                    Tab(
                        selected = selectedTabIndex == 1,
                        onClick = { selectedTabIndex = 1 },
                        text = {
                            Text(
                                "Workspace (${workspaceFiles.size})",
                                color = if (selectedTabIndex == 1) AlphaGold else AlphaGray,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    )
                }
            }
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (selectedTabIndex == 0) {
                if (attachments.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PermMedia,
                            contentDescription = null,
                            tint = AlphaGold,
                            modifier = Modifier.size(52.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No Images or Files Yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AlphaSoftWhite
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Attachments you share with Alpha AI using the + button will appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AlphaGray,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(attachments, key = { it.id }) { item ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onOpenConversation(item.conversationId) },
                                color = AlphaCharcoal,
                                border = BorderStroke(1.dp, AlphaHairline)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val fileExists = File(item.localPath).exists()
                                    if (item.isImage && fileExists) {
                                        AsyncImage(
                                            model = File(item.localPath),
                                            contentDescription = item.fileName,
                                            modifier = Modifier
                                                .size(52.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Surface(
                                            modifier = Modifier.size(52.dp),
                                            shape = RoundedCornerShape(10.dp),
                                            color = AlphaCharcoalElevated,
                                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = if (item.isImage) Icons.Default.Image else Icons.Default.Description,
                                                    contentDescription = null,
                                                    tint = AlphaGold,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.fileName,
                                            color = AlphaSoftWhite,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "${AttachmentHelper.formatFileSize(item.sizeBytes)} • ${dateFormat.format(Date(item.createdAt))}",
                                            color = AlphaGray,
                                            fontSize = 11.sp
                                        )
                                    }

                                    IconButton(onClick = { onDeleteAttachment(item.id) }) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Remove Attachment Record",
                                            tint = AlphaGray,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (workspaceFiles.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderCopy,
                            contentDescription = null,
                            tint = AlphaGold,
                            modifier = Modifier.size(52.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Workspace Is Empty",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AlphaSoftWhite
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Saved code files, project ZIP archives, and formatted AI documents appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AlphaGray,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(workspaceFiles, key = { it.id }) { file ->
                            val inferredMime = when (file.fileName.substringAfterLast('.', "").lowercase()) {
                                "zip" -> "application/zip"
                                "md" -> "text/markdown"
                                "html", "htm" -> "text/html"
                                "json" -> "application/json"
                                "png" -> "image/png"
                                "jpg", "jpeg" -> "image/jpeg"
                                else -> if (file.category.equals("Images", ignoreCase = true)) "image/*" else "text/plain"
                            }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onShareLocalArtifact(file.localPath, inferredMime) },
                                color = AlphaCharcoal,
                                border = BorderStroke(1.dp, AlphaHairline)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        modifier = Modifier.size(48.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        color = AlphaCharcoalElevated,
                                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = when (file.category.lowercase()) {
                                                    "code" -> Icons.Default.Code
                                                    "archives" -> Icons.Default.FolderZip
                                                    else -> Icons.Default.Description
                                                },
                                                contentDescription = null,
                                                tint = AlphaGold,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = file.fileName,
                                            color = AlphaSoftWhite,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "${file.category} • ${file.projectName} • ${AttachmentHelper.formatFileSize(file.sizeBytes)}",
                                            color = AlphaChampagneGold,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    IconButton(onClick = { onShareLocalArtifact(file.localPath, inferredMime) }) {
                                        Icon(
                                            imageVector = Icons.Default.Share,
                                            contentDescription = "Export Workspace File",
                                            tint = AlphaGold,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                    IconButton(onClick = { onDeleteWorkspaceFile(file.id) }) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Delete Workspace File",
                                            tint = AlphaGray,
                                            modifier = Modifier.size(19.dp)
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
