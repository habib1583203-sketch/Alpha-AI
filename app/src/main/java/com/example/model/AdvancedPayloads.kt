package com.example.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Structured payloads persisted in MessageEntity.structuredPayloadJson so rich cards
 * (Wikimedia real photographs, automated emails, generated documents, coding workspaces)
 * remain interactive across restarts and rotations.
 */
data class RealPhotoSearchResult(
    val title: String,
    val imageUrl: String,
    val thumbnailUrl: String,
    val pageUrl: String,
    val artist: String = "Wikimedia Commons Contributor",
    val license: String = "Open / Attribution",
    val source: String = "Wikimedia Commons"
)

data class EmailDraftPayload(
    val to: String,
    val subject: String,
    val body: String
)

data class DocumentArtifactPayload(
    val id: String,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val localPath: String,
    val previewSnippet: String,
    val formatLabel: String = "Document"
)

data class ProjectFileSpec(
    val relativePath: String,
    val language: String,
    val content: String
)

data class ProjectWorkspacePayload(
    val projectName: String,
    val rootLanguage: String,
    val files: List<ProjectFileSpec>,
    val localDir: String,
    val zipExportPath: String? = null
)

data class HtmlPreviewPayload(
    val title: String,
    val htmlDocument: String
)

data class AssistantRichPayload(
    val activePersonalityBadge: String? = null,
    val realPhotos: List<RealPhotoSearchResult> = emptyList(),
    val emailDraft: EmailDraftPayload? = null,
    val documentArtifact: DocumentArtifactPayload? = null,
    val projectWorkspace: ProjectWorkspacePayload? = null,
    val htmlPreview: HtmlPreviewPayload? = null,
    val editFollowUpPromptHint: String? = null
) {
    fun toJsonString(): String {
        val root = JSONObject()
        if (!activePersonalityBadge.isNullOrBlank()) {
            root.put("activePersonalityBadge", activePersonalityBadge)
        }
        if (!editFollowUpPromptHint.isNullOrBlank()) {
            root.put("editFollowUpPromptHint", editFollowUpPromptHint)
        }
        if (realPhotos.isNotEmpty()) {
            val arr = JSONArray()
            realPhotos.forEach { photo ->
                arr.put(
                    JSONObject().apply {
                        put("title", photo.title)
                        put("imageUrl", photo.imageUrl)
                        put("thumbnailUrl", photo.thumbnailUrl)
                        put("pageUrl", photo.pageUrl)
                        put("artist", photo.artist)
                        put("license", photo.license)
                        put("source", photo.source)
                    }
                )
            }
            root.put("realPhotos", arr)
        }
        emailDraft?.let { email ->
            root.put(
                "emailDraft",
                JSONObject().apply {
                    put("to", email.to)
                    put("subject", email.subject)
                    put("body", email.body)
                }
            )
        }
        documentArtifact?.let { doc ->
            root.put(
                "documentArtifact",
                JSONObject().apply {
                    put("id", doc.id)
                    put("title", doc.title)
                    put("fileName", doc.fileName)
                    put("mimeType", doc.mimeType)
                    put("localPath", doc.localPath)
                    put("previewSnippet", doc.previewSnippet)
                    put("formatLabel", doc.formatLabel)
                }
            )
        }
        projectWorkspace?.let { proj ->
            val filesArr = JSONArray()
            proj.files.forEach { file ->
                filesArr.put(
                    JSONObject().apply {
                        put("relativePath", file.relativePath)
                        put("language", file.language)
                        put("content", file.content)
                    }
                )
            }
            root.put(
                "projectWorkspace",
                JSONObject().apply {
                    put("projectName", proj.projectName)
                    put("rootLanguage", proj.rootLanguage)
                    put("localDir", proj.localDir)
                    if (!proj.zipExportPath.isNullOrBlank()) {
                        put("zipExportPath", proj.zipExportPath)
                    }
                    put("files", filesArr)
                }
            )
        }
        htmlPreview?.let { preview ->
            root.put(
                "htmlPreview",
                JSONObject().apply {
                    put("title", preview.title)
                    put("htmlDocument", preview.htmlDocument)
                }
            )
        }
        return root.toString()
    }

    companion object {
        fun fromJsonString(raw: String?): AssistantRichPayload? {
            if (raw.isNullOrBlank()) return null
            return try {
                val root = JSONObject(raw)
                val photos = mutableListOf<RealPhotoSearchResult>()
                root.optJSONArray("realPhotos")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val thumb = obj.optString("thumbnailUrl")
                        val img = obj.optString("imageUrl")
                        val page = obj.optString("pageUrl")
                        if (thumb.isNotBlank() || img.isNotBlank()) {
                            photos.add(
                                RealPhotoSearchResult(
                                    title = obj.optString("title"),
                                    imageUrl = img.ifBlank { thumb },
                                    thumbnailUrl = thumb.ifBlank { img },
                                    pageUrl = page,
                                    artist = obj.optString("artist", "Wikimedia Commons"),
                                    license = obj.optString("license", "Open License"),
                                    source = obj.optString("source", "Wikimedia Commons")
                                )
                            )
                        }
                    }
                }

                val email = root.optJSONObject("emailDraft")?.let { obj ->
                    EmailDraftPayload(
                        to = obj.optString("to"),
                        subject = obj.optString("subject"),
                        body = obj.optString("body")
                    )
                }

                val doc = root.optJSONObject("documentArtifact")?.let { obj ->
                    DocumentArtifactPayload(
                        id = obj.optString("id"),
                        title = obj.optString("title"),
                        fileName = obj.optString("fileName"),
                        mimeType = obj.optString("mimeType"),
                        localPath = obj.optString("localPath"),
                        previewSnippet = obj.optString("previewSnippet"),
                        formatLabel = obj.optString("formatLabel", "Document")
                    )
                }

                val proj = root.optJSONObject("projectWorkspace")?.let { obj ->
                    val fileList = mutableListOf<ProjectFileSpec>()
                    obj.optJSONArray("files")?.let { fArr ->
                        for (i in 0 until fArr.length()) {
                            val f = fArr.optJSONObject(i) ?: continue
                            fileList.add(
                                ProjectFileSpec(
                                    relativePath = f.optString("relativePath"),
                                    language = f.optString("language"),
                                    content = f.optString("content")
                                )
                            )
                        }
                    }
                    ProjectWorkspacePayload(
                        projectName = obj.optString("projectName"),
                        rootLanguage = obj.optString("rootLanguage"),
                        files = fileList,
                        localDir = obj.optString("localDir"),
                        zipExportPath = obj.optString("zipExportPath").takeIf { it.isNotBlank() }
                    )
                }

                val preview = root.optJSONObject("htmlPreview")?.let { obj ->
                    HtmlPreviewPayload(
                        title = obj.optString("title"),
                        htmlDocument = obj.optString("htmlDocument")
                    )
                }

                AssistantRichPayload(
                    activePersonalityBadge = root.optString("activePersonalityBadge").takeIf { it.isNotBlank() },
                    realPhotos = photos,
                    emailDraft = email,
                    documentArtifact = doc,
                    projectWorkspace = proj,
                    htmlPreview = preview,
                    editFollowUpPromptHint = root.optString("editFollowUpPromptHint").takeIf { it.isNotBlank() }
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
