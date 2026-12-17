package com.example.ui.screens.creator

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.aistudio.alphaai.phrone.R
import com.example.model.CreatorInfo
import com.example.model.VisibilityLevel
import com.example.ui.theme.*
import com.example.util.CreatorKnowledgeManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorInfoScreen(
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val creator = CreatorInfo()
    val publicRecords by CreatorKnowledgeManager.publicRecordsFlow.collectAsStateWithLifecycle()
    val publicMedia by CreatorKnowledgeManager.publicMediaFlow.collectAsStateWithLifecycle()
    val approvedRecords = publicRecords.filter { it.visibility == VisibilityLevel.PUBLIC }
    val approvedMedia = publicMedia.filter { it.visibility == VisibilityLevel.PUBLIC }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Creator Profile", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AlphaTextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaSurface)
            )
        },
        containerColor = AlphaBlack
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .testTag("creator_info_list"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                Box(
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .border(
                            width = 2.5.dp,
                            brush = Brush.sweepGradient(listOf(AlphaGold, AlphaChampagneGold, AlphaGold)),
                            shape = RoundedCornerShape(24.dp)
                        )
                        .background(AlphaSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.creator_habibullah),
                        contentDescription = "Habibullah Official Creator Photo",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = creator.name,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaTextPrimary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = "Verified Creator",
                        tint = AlphaChampagneGold,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = "Creator & Developer of Alpha AI",
                    style = MaterialTheme.typography.bodyLarge,
                    color = AlphaChampagneGold,
                    fontWeight = FontWeight.Medium
                )

                Text(
                    text = "${creator.country} • ${creator.background}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaTextSecondary
                )
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaSurface,
                    border = BorderStroke(1.dp, AlphaHairline)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "OFFICIAL PROFILE DETAILS",
                            style = MaterialTheme.typography.labelMedium,
                            color = AlphaGold,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        CreatorDetailRow(icon = Icons.Default.Person, label = "Full Name", value = creator.name)
                        HorizontalDivider(color = AlphaOutline.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 8.dp))

                        CreatorDetailRow(
                            icon = Icons.Default.Public,
                            label = "Country & Ethnicity",
                            value = "${creator.country} (${creator.background})"
                        )
                        HorizontalDivider(color = AlphaOutline.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 8.dp))

                        CreatorDetailRow(
                            icon = Icons.Default.School,
                            label = "Education & Subject",
                            value = "${creator.education} • ${creator.subject}"
                        )
                        HorizontalDivider(color = AlphaOutline.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 8.dp))

                        CreatorDetailRow(icon = Icons.Default.Code, label = "Project Role", value = creator.role)
                    }
                }
            }

            if (approvedRecords.isNotEmpty()) {
                item {
                    Text(
                        text = "PUBLIC CREATOR KNOWLEDGE",
                        style = MaterialTheme.typography.labelMedium,
                        color = AlphaGold,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                items(approvedRecords, key = { it.id }) { record ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaSurface,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = record.title,
                                    color = AlphaTextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = record.category,
                                    color = AlphaGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            val sourceLanguage = CreatorKnowledgeManager.detectRecordSourceLanguage(record)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (record.eventDate.isNotBlank()) record.eventDate else "Verified Public Record",
                                    color = AlphaChampagneGold,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = "Source: $sourceLanguage",
                                    color = AlphaTextSecondary,
                                    fontSize = 10.sp
                                )
                            }
                            Text(
                                text = record.content,
                                color = AlphaTextSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            }

            if (approvedMedia.isNotEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "APPROVED PUBLIC MEDIA",
                            style = MaterialTheme.typography.labelMedium,
                            color = AlphaGold,
                            fontWeight = FontWeight.Bold
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(approvedMedia, key = { it.id }) { media ->
                                Surface(
                                    modifier = Modifier.width(220.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    color = AlphaSurface,
                                    border = BorderStroke(1.dp, AlphaHairline)
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        AsyncImage(
                                            model = media.url,
                                            contentDescription = media.title,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(130.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = media.title,
                                            color = AlphaTextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            maxLines = 1
                                        )
                                        if (media.caption.isNotBlank()) {
                                            Text(
                                                text = media.caption,
                                                color = AlphaTextSecondary,
                                                fontSize = 11.sp,
                                                maxLines = 2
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
}

@Composable
fun CreatorDetailRow(icon: ImageVector, label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = AlphaGold,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = AlphaTextSecondary,
            modifier = Modifier.width(120.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = AlphaTextPrimary,
            modifier = Modifier.weight(1f)
        )
    }
}
