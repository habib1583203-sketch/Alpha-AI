package com.example.ui.screens.admin

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.CreatorKnowledgeCategories
import com.example.model.CreatorMediaCategories
import com.example.model.VisibilityLevel
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun ChangeAdminPasswordDialog(
    errorText: String?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (currentPassword: String, newPassword: String, confirmPassword: String) -> Unit
) {
    var currentPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Change Administrator Password", color = AlphaTextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Requires your current password and a strong new password (10+ chars, upper, lower, number, symbol).",
                    color = AlphaTextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = currentPw,
                    onValueChange = { currentPw = it },
                    label = { Text("Current Password", color = AlphaTextSecondary) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("change_pw_current"),
                    colors = adminTextFieldColors()
                )
                OutlinedTextField(
                    value = newPw,
                    onValueChange = { newPw = it },
                    label = { Text("New Strong Password", color = AlphaTextSecondary) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("change_pw_new"),
                    colors = adminTextFieldColors()
                )
                OutlinedTextField(
                    value = confirmPw,
                    onValueChange = { confirmPw = it },
                    label = { Text("Confirm New Password", color = AlphaTextSecondary) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("change_pw_confirm"),
                    colors = adminTextFieldColors()
                )
                if (!errorText.isNullOrBlank()) {
                    Text(text = errorText, color = AlphaError, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = { onSubmit(currentPw, newPw, confirmPw) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("change_pw_submit")
            ) {
                Text("Update Password", color = AlphaGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                Text("Cancel", color = AlphaTextPrimary)
            }
        },
        containerColor = AlphaSurface
    )
}

@Composable
fun OwnerPasswordRecoveryDialog(
    defaultOwnerEmail: String,
    errorText: String?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (confirmedEmail: String, newPassword: String, confirmPassword: String) -> Unit
) {
    var ownerEmailInput by remember { mutableStateOf(defaultOwnerEmail) }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Owner Account Recovery", color = AlphaTextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Confirm your server-verified owner Google email and set a new strong password (10+ chars, upper, lower, number, symbol).",
                    color = AlphaTextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = ownerEmailInput,
                    onValueChange = { ownerEmailInput = it },
                    label = { Text("Authorized Owner Email", color = AlphaTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("recover_owner_email"),
                    colors = adminTextFieldColors()
                )
                OutlinedTextField(
                    value = newPw,
                    onValueChange = { newPw = it },
                    label = { Text("New Strong Password", color = AlphaTextSecondary) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("recover_owner_new_pw"),
                    colors = adminTextFieldColors()
                )
                OutlinedTextField(
                    value = confirmPw,
                    onValueChange = { confirmPw = it },
                    label = { Text("Confirm New Password", color = AlphaTextSecondary) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("recover_owner_confirm_pw"),
                    colors = adminTextFieldColors()
                )
                if (!errorText.isNullOrBlank()) {
                    Text(text = errorText, color = AlphaError, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = { onSubmit(ownerEmailInput, newPw, confirmPw) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("recover_owner_submit")
            ) {
                Text("Reset Password & Unlock", color = AlphaGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                Text("Cancel", color = AlphaTextPrimary)
            }
        },
        containerColor = AlphaSurface
    )
}

@Composable
fun KnowledgeEditorDialog(
    initialRecord: AdminKnowledgeRecord?,
    availableMedia: List<AdminMediaRecord>,
    isBusy: Boolean,
    onExtractDocument: suspend (Uri) -> Result<Pair<String, String>>,
    onDismiss: () -> Unit,
    onSave: (AdminKnowledgeRecord) -> Unit
) {
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(initialRecord?.title.orEmpty()) }
    var content by remember { mutableStateOf(initialRecord?.content.orEmpty()) }
    var category by remember { mutableStateOf(initialRecord?.category ?: CreatorKnowledgeCategories.ALL.first()) }
    var eventDate by remember { mutableStateOf(initialRecord?.eventDate.orEmpty()) }
    var tagsInput by remember { mutableStateOf(initialRecord?.tags?.joinToString(", ").orEmpty()) }
    var visibility by remember { mutableStateOf(initialRecord?.visibility ?: VisibilityLevel.PUBLIC) }
    var selectedMediaIds by remember { mutableStateOf(initialRecord?.linkedMediaIds?.toSet() ?: emptySet()) }
    var documentName by remember { mutableStateOf(initialRecord?.documentName) }
    var documentText by remember { mutableStateOf(initialRecord?.documentText) }
    var localError by remember { mutableStateOf<String?>(null) }

    val docPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = onExtractDocument(uri)
                res.onSuccess { (name, text) ->
                    documentName = name
                    documentText = text
                    localError = null
                }.onFailure { err ->
                    localError = err.localizedMessage ?: "Failed extracting document."
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initialRecord == null) "Add Creator Knowledge" else "Edit Creator Knowledge",
                color = AlphaTextPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it; localError = null },
                    label = { Text("Title", color = AlphaTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("knowledge_title_input"),
                    colors = adminTextFieldColors()
                )

                Text("Category", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CreatorKnowledgeCategories.ALL.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AlphaGold,
                                selectedLabelColor = AlphaDeepBlack
                            )
                        )
                    }
                }

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it; localError = null },
                    label = { Text("Details / Facts", color = AlphaTextSecondary) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 160.dp).testTag("knowledge_content_input"),
                    colors = adminTextFieldColors()
                )

                OutlinedTextField(
                    value = eventDate,
                    onValueChange = { eventDate = it },
                    label = { Text("Date / Milestone (optional)", color = AlphaTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = adminTextFieldColors()
                )

                OutlinedTextField(
                    value = tagsInput,
                    onValueChange = { tagsInput = it },
                    label = { Text("Tags (comma-separated)", color = AlphaTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = adminTextFieldColors()
                )

                Text("Visibility Control", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VisibilityLevel.entries.forEach { level ->
                        FilterChip(
                            selected = visibility == level,
                            onClick = { visibility = level },
                            label = { Text(level.name, fontSize = 11.sp) },
                            modifier = Modifier.testTag("knowledge_vis_${level.name}"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = when (level) {
                                    VisibilityLevel.PUBLIC -> AlphaGold
                                    VisibilityLevel.PRIVATE -> AlphaSurfaceVariant
                                    VisibilityLevel.ADMIN_ONLY -> AlphaError
                                },
                                selectedLabelColor = if (level == VisibilityLevel.PUBLIC) AlphaDeepBlack else AlphaTextPrimary
                            )
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        docPickerLauncher.launch(
                            arrayOf(
                                "text/plain",
                                "application/pdf",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                            )
                        )
                    },
                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = documentName?.let { "Attached: $it" } ?: "Attach Note / TXT / PDF / DOCX",
                        color = AlphaTextPrimary,
                        fontSize = 12.sp
                    )
                }

                if (availableMedia.isNotEmpty()) {
                    Text("Link Media Items (Optional)", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        availableMedia.forEach { media ->
                            val isSelected = media.id in selectedMediaIds
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedMediaIds = if (isSelected) {
                                        selectedMediaIds - media.id
                                    } else {
                                        selectedMediaIds + media.id
                                    }
                                },
                                label = { Text(media.title.take(18), fontSize = 11.sp) }
                            )
                        }
                    }
                }

                if (!localError.isNullOrBlank()) {
                    Text(text = localError!!, color = AlphaError, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = {
                    if (title.isBlank() || content.isBlank()) {
                        localError = "Title and content are required."
                        return@TextButton
                    }
                    val parsedTags = tagsInput.split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(10)
                    val record = (initialRecord ?: AdminKnowledgeRecord(
                        title = title,
                        content = content
                    )).copy(
                        title = title.trim(),
                        content = content.trim(),
                        category = category,
                        visibility = visibility,
                        tags = parsedTags,
                        eventDate = eventDate.trim(),
                        linkedMediaIds = selectedMediaIds.toList(),
                        documentName = documentName,
                        documentText = documentText,
                        updatedAt = System.currentTimeMillis()
                    )
                    onSave(record)
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("save_knowledge_btn")
            ) {
                Text("Save", color = AlphaGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                Text("Cancel", color = AlphaTextPrimary)
            }
        },
        containerColor = AlphaSurface
    )
}

@Composable
fun MediaEditorDialog(
    initialMedia: AdminMediaRecord?,
    availableKnowledge: List<AdminKnowledgeRecord>,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onUploadUri: (uri: Uri, title: String, caption: String, category: String, visibility: VisibilityLevel, linkedIds: List<String>) -> Unit,
    onSaveMetadata: (AdminMediaRecord) -> Unit
) {
    var title by remember { mutableStateOf(initialMedia?.title.orEmpty()) }
    var caption by remember { mutableStateOf(initialMedia?.caption.orEmpty()) }
    var category by remember { mutableStateOf(initialMedia?.category ?: CreatorMediaCategories.ALL.first()) }
    var visibility by remember { mutableStateOf(initialMedia?.visibility ?: VisibilityLevel.PUBLIC) }
    var urlInput by remember { mutableStateOf(initialMedia?.url.orEmpty()) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedKnowledgeIds by remember { mutableStateOf(initialMedia?.linkedKnowledgeIds?.toSet() ?: emptySet()) }
    var localError by remember { mutableStateOf<String?>(null) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pickedUri = uri
            localError = null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initialMedia == null) "Upload Creator Media" else "Edit Media Record",
                color = AlphaTextPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val previewModel: Any? = pickedUri ?: urlInput.takeIf { it.isNotBlank() }
                if (previewModel != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AlphaSurfaceVariant,
                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text("Preview", color = AlphaGold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(6.dp))
                            AsyncImage(
                                model = previewModel,
                                contentDescription = "Selected media preview",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(140.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                }

                if (initialMedia == null) {
                    OutlinedButton(
                        onClick = {
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        border = BorderStroke(1.dp, AlphaGold),
                        modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("pick_media_photo_btn")
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (pickedUri != null) "Change Selected Photo" else "Pick Photo from Device",
                            color = AlphaGold,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (pickedUri == null) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it; localError = null },
                        label = { Text("Or HTTPS Image URL", color = AlphaTextSecondary) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("media_url_input"),
                        colors = adminTextFieldColors()
                    )
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it; localError = null },
                    label = { Text("Photo Title", color = AlphaTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("media_title_input"),
                    colors = adminTextFieldColors()
                )

                OutlinedTextField(
                    value = caption,
                    onValueChange = { caption = it },
                    label = { Text("Caption / Description", color = AlphaTextSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = adminTextFieldColors()
                )

                Text("Category", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CreatorMediaCategories.ALL.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AlphaGold,
                                selectedLabelColor = AlphaDeepBlack
                            )
                        )
                    }
                }

                Text("Visibility Control", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VisibilityLevel.entries.forEach { level ->
                        FilterChip(
                            selected = visibility == level,
                            onClick = { visibility = level },
                            label = { Text(level.name, fontSize = 11.sp) },
                            modifier = Modifier.testTag("media_vis_${level.name}"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = when (level) {
                                    VisibilityLevel.PUBLIC -> AlphaGold
                                    VisibilityLevel.PRIVATE -> AlphaSurfaceVariant
                                    VisibilityLevel.ADMIN_ONLY -> AlphaError
                                },
                                selectedLabelColor = if (level == VisibilityLevel.PUBLIC) AlphaDeepBlack else AlphaTextPrimary
                            )
                        )
                    }
                }

                if (availableKnowledge.isNotEmpty()) {
                    Text("Link to Knowledge Records", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        availableKnowledge.forEach { rec ->
                            val isSelected = rec.id in selectedKnowledgeIds
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedKnowledgeIds = if (isSelected) {
                                        selectedKnowledgeIds - rec.id
                                    } else {
                                        selectedKnowledgeIds + rec.id
                                    }
                                },
                                label = { Text(rec.title.take(18), fontSize = 11.sp) }
                            )
                        }
                    }
                }

                if (!localError.isNullOrBlank()) {
                    Text(text = localError!!, color = AlphaError, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = {
                    if (title.isBlank()) {
                        localError = "Photo title is required."
                        return@TextButton
                    }
                    val chosenUri = pickedUri
                    if (chosenUri != null) {
                        onUploadUri(
                            chosenUri,
                            title.trim(),
                            caption.trim(),
                            category,
                            visibility,
                            selectedKnowledgeIds.toList()
                        )
                    } else {
                        val trimmedUrl = urlInput.trim()
                        if (!trimmedUrl.startsWith("https://")) {
                            localError = "Pick a photo from your device or enter a valid HTTPS image URL."
                            return@TextButton
                        }
                        val updated = (initialMedia ?: AdminMediaRecord(
                            title = title.trim(),
                            url = trimmedUrl
                        )).copy(
                            title = title.trim(),
                            url = trimmedUrl,
                            caption = caption.trim(),
                            category = category,
                            visibility = visibility,
                            linkedKnowledgeIds = selectedKnowledgeIds.toList(),
                            updatedAt = System.currentTimeMillis()
                        )
                        onSaveMetadata(updated)
                    }
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("save_media_btn")
            ) {
                Text(
                    text = if (initialMedia == null) "Publish" else "Save Changes",
                    color = AlphaGold,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                Text("Cancel", color = AlphaTextPrimary)
            }
        },
        containerColor = AlphaSurface
    )
}

@Composable
internal fun adminTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AlphaGold,
    unfocusedBorderColor = AlphaHairline,
    focusedTextColor = AlphaTextPrimary,
    unfocusedTextColor = AlphaTextPrimary
)
