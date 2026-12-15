package com.example.ui.screens.creator

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aistudio.alphaai.phrone.R
import com.example.model.CreatorInfo
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorInfoScreen(
    onBack: () -> Unit
) {
    val creator = CreatorInfo()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Creator Profile", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Back", tint = AlphaTextPrimary)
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                // Large Creator Avatar & Verified Badge
                Box(
                    modifier = Modifier
                        .size(110.dp)
                        .clip(CircleShape)
                        .border(
                            width = 3.dp,
                            brush = Brush.sweepGradient(listOf(AlphaElectricBlue, AlphaElectricBlueLight, AlphaElectricBlue)),
                            shape = CircleShape
                        )
                        .background(AlphaSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.creator_habibullah),
                        contentDescription = "Habibullah Profile",
                        modifier = Modifier
                            .size(110.dp)
                            .clip(CircleShape),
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
                        tint = AlphaElectricBlueLight,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = "Creator & Developer of Alpha AI",
                    style = MaterialTheme.typography.bodyLarge,
                    color = AlphaElectricBlueLight,
                    fontWeight = FontWeight.Medium
                )

                Text(
                    text = "${creator.country} • ${creator.background}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaTextSecondary
                )
            }

            item {
                // Key Bio Highlights
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaSurface
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "OFFICIAL PROFILE DETAILS",
                            style = MaterialTheme.typography.labelMedium,
                            color = AlphaElectricBlue,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        CreatorDetailRow(
                            icon = Icons.Default.Person,
                            label = "Full Name",
                            value = creator.name
                        )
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

                        CreatorDetailRow(
                            icon = Icons.Default.Cake,
                            label = "Age",
                            value = "${creator.age} years old"
                        )
                        HorizontalDivider(color = AlphaOutline.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 8.dp))

                        CreatorDetailRow(
                            icon = Icons.Default.Code,
                            label = "Project Role",
                            value = creator.role
                        )
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaSurfaceVariant
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = AlphaElectricBlueLight,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "About Alpha AI Project",
                                fontWeight = FontWeight.SemiBold,
                                color = AlphaTextPrimary,
                                fontSize = 14.sp
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Alpha AI was designed and developed by Habibullah, a 17-year-old student from Pakistan studying Computer Science in Grade 10. The application integrates modern Android architecture, real-time voice streaming, and cloud AI models to deliver a responsive personal assistant experience.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextSecondary,
                            lineHeight = 18.sp
                        )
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
            tint = AlphaElectricBlue,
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
