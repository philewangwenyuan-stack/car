package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.request.project.AddFileFolderRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileMutationResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import retrofit2.HttpException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 将编辑工作区中的最终 `project_index.json` 及 `Android/task_index.json` 安全替换到文件服务器。
 */
@Singleton
class ProjectIndexPublisher @Inject constructor(
    private val networkDataSource: ProjectNetworkDataSource,
    private val fileDataExchange: FileDataExchange,
) {
    /**
     * 覆盖上传项目索引并严格校验服务端返回的文件引用。
     *
     * @param token APP 当前登录 Token。
     * @param projectId 当前项目 ID。
     * @param projectIndexFile 本地最终项目索引。
     * @return 成功时返回服务器最终有效文件 ID。
     */
    suspend fun publish(
        token: String,
        projectId: String,
        projectFolderId: String,
        projectIndexFile: File,
        verifyLegacyReceipt: Boolean = false,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            require(projectFolderId.isNotBlank()) { "$TILE_CARRIER_PROJECT_NAME 目录 ID 为空" }
            require(projectIndexFile.isFile) { "project_index.json 不存在" }

            val response = networkDataSource.uploadFileToFolder(
                token = token,
                regionId = projectFolderId.toRequestBody(TEXT_MEDIA_TYPE),
                overwrite = true.toString().toRequestBody(TEXT_MEDIA_TYPE),
                file = MultipartBody.Part.createFormData(
                    name = "File",
                    filename = PROJECT_INDEX_FILE,
                    body = projectIndexFile.asRequestBody(JSON_MEDIA_TYPE),
                ),
            )
            check(response.isSucceeded) {
                response.message?.takeIf(String::isNotBlank) ?: "项目索引上传失败"
            }
            if (verifyLegacyReceipt && response.overwrittenFlag() == null) {
                val id = response.uploadedFileId(PROJECT_INDEX_FILE)
                verifyProjectIndexUpload(token, projectId, projectFolderId, id, projectIndexFile)
                id
            } else {
                response.requireOverwrittenFileId(PROJECT_INDEX_FILE)
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 发布 Android 任务索引。平台拒绝创建两个任务目录且无法查询它们时，使用项目根目录。
     *
     * 上传成功后校验文件 ID 和下载地址。只返回文件 ID 时，按目录回查文件。
     * 任一检查失败时，文件可能已经在云端完成覆盖；本方法不会回滚它。
     * 方法自身不加锁，调用方应在共享项目锁内完成读取、编辑及发布，避免同进程并发覆盖。
     *
     * @param token APP 当前登录 Token。
     * @param projectId 当前项目 ID。
     * @param taskIndexFile 本地 `Android/task_index.json` 文件。
     * @return 成功时返回服务器文件 ID。
     */
    suspend fun publishAndroidTaskIndex(
        token: String,
        projectId: String,
        projectFolderId: String,
        androidFolderId: String?,
        taskIndexFile: File,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            require(projectFolderId.isNotBlank()) { "$TILE_CARRIER_PROJECT_NAME 目录 ID 为空" }
            require(taskIndexFile.isFile) { "Android/task_index.json 不存在" }

            val resolvedAndroidFolderId = resolveAndroidFolderId(
                token, projectId, projectFolderId, androidFolderId,
            )

            val response = networkDataSource.uploadFileToFolder(
                token = token,
                regionId = resolvedAndroidFolderId.toRequestBody(TEXT_MEDIA_TYPE),
                overwrite = true.toString().toRequestBody(TEXT_MEDIA_TYPE),
                file = MultipartBody.Part.createFormData(
                    name = "File",
                    filename = TASK_INDEX_FILE,
                    body = taskIndexFile.asRequestBody(JSON_MEDIA_TYPE),
                ),
            )
            check(response.isSucceeded) {
                response.message?.takeIf(String::isNotBlank) ?: "Android 任务索引上传失败"
            }
            val id = response.uploadedFileId(TASK_INDEX_FILE)
            if (!response.hasDownloadUrl()) {
                // Some deployments return only the ID on initial upload.
                val files = fileDataExchange.getFolderFiles(
                    token, projectId, resolvedAndroidFolderId, TASK_INDEX_FILE,
                ).getOrThrow()
                check(files.any { file ->
                    file.id == id && (file.fileFullName ?: file.fileName).equals(TASK_INDEX_FILE, true) &&
                        !file.downloadUrl.isNullOrBlank()
                }) { "Android 任务索引上传后未在目标目录查到文件 $id" }
            }
            id
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun resolveAndroidFolderId(
        token: String,
        projectId: String,
        projectFolderId: String,
        knownFolderId: String?,
    ): String {
        knownFolderId?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        suspend fun lookup(): String? {
            val response = networkDataSource.getAllFileDocumentTree(
                token, ProjectFileTreeRequest(projectId, parentId = projectFolderId),
            )
            check(response.isSucceeded) { response.message ?: "查询 Android 文件夹失败" }
            val root = response.data.findDirectoryById(projectFolderId)
            val children = root?.children.orEmpty() + response.data.filter { it.parentId == projectFolderId }
            return children.taskIndexFolderId(projectFolderId)
        }

        lookup()?.let { return it }
        val fallback = androidTaskFallbackFolder(projectFolderId)
        for (name in listOf(ANDROID_TASK_FOLDER, fallback)) {
            var duplicate: String? = null
            try {
                val response = networkDataSource.addFileFolder(
                    token, AddFileFolderRequest(projectId, projectFolderId, name, type = 3, orderNum = 0),
                )
                if (response.isSucceeded) {
                    val id = response.id?.trim()?.takeIf(String::isNotEmpty)
                        ?: response.data.findStringId() ?: response.result.findStringId()
                    if (id != null) return id
                } else {
                    val message = response.message ?: "创建任务索引文件夹失败"
                    check(response.code == 409 || message.contains("已存在") ||
                        message.contains("already exists", ignoreCase = true)) { message }
                    duplicate = message
                }
            } catch (error: HttpException) {
                if (error.code() != 409) throw error
                duplicate = error.message()
            }

            repeat(3) { attempt ->
                if (attempt > 0) delay(200)
                lookup()?.let { return it }
            }
            // A reserved name may be absent from the tree. Switch only after a confirmed conflict.
            if (duplicate == null) {
                error("无法定位项目任务索引目录 $name${duplicate?.let { "（$it）" }.orEmpty()}")
            }
        }
        // Both folder names are reserved but absent from the directory tree. Reuse the
        // confirmed project root so later writes can read the same index by folder ID.
        return projectFolderId
    }

    /** Older deployments only return a file ID. Verify the single active file and its contents. */
    private suspend fun verifyProjectIndexUpload(
        token: String,
        projectId: String,
        folderId: String,
        uploadedId: String,
        expected: File,
    ) {
        val files = fileDataExchange.getFolderFiles(token, projectId, folderId, PROJECT_INDEX_FILE)
            .getOrThrow().filter {
                val fileFolder = it.regionId?.takeIf(String::isNotBlank) ?: it.parentId
                (it.fileFullName ?: it.fileName).equals(PROJECT_INDEX_FILE, true) &&
                    (fileFolder.isNullOrBlank() || fileFolder == folderId)
            }
        val active = files.singleOrNull()
        check(active != null && active.id == uploadedId && !active.downloadUrl.isNullOrBlank()) {
            "无法确认项目索引覆盖：服务器未返回唯一有效的新文件"
        }
        val verified = File.createTempFile("project-index-", ".verify", expected.absoluteFile.parentFile)
        try {
            fileDataExchange.downloadFile(requireNotNull(active.downloadUrl), verified).getOrThrow()
            check(verified.readBytes().contentEquals(expected.readBytes())) { "项目索引回读内容与上传内容不一致" }
        } finally {
            verified.delete()
        }
    }

    private companion object {
        const val TILE_CARRIER_PROJECT_NAME = "TileCarrierProject"
        const val PROJECT_INDEX_FILE = "project_index.json"
        const val TASK_INDEX_FILE = "task_index.json"
        val TEXT_MEDIA_TYPE = "text/plain".toMediaType()
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

private fun List<ProjectFileTreeNode>.findDirectoryById(id: String): ProjectFileTreeNode? =
    asSequence().mapNotNull { node ->
        node.takeIf { it.isDirectoryNode && it.folderId == id }
            ?: node.children.orEmpty().findDirectoryById(id)
    }.firstOrNull()

/** 兼容上传响应直接字符串或嵌套对象中的文件 ID。 */
private fun JsonElement?.findStringId(): String? = when (this) {
    is JsonPrimitive -> contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    is JsonObject -> listOf("id", "fileId", "data", "result")
        .firstNotNullOfOrNull { key -> get(key).findStringId() }
    else -> null
}

/** 从上传回执的顶层或嵌套对象解析文件 ID。 */
private fun ProjectFileMutationResponse.uploadedFileId(fileName: String): String =
    id?.trim()?.takeIf(String::isNotEmpty)
        ?: fileId?.trim()?.takeIf(String::isNotEmpty)
        ?: data.findStringId()
        ?: result.findStringId()
        ?: error("$fileName 上传响应缺少文件 ID")

private fun ProjectFileMutationResponse.hasDownloadUrl(): Boolean =
    !(downloadUrl?.trim()?.takeIf(String::isNotEmpty)
        ?: data.findDownloadUrl() ?: result.findDownloadUrl()).isNullOrEmpty()

private fun ProjectFileMutationResponse.requireOverwrittenFileId(fileName: String): String {
    val uploadedId = uploadedFileId(fileName)
    check(hasDownloadUrl()) { "$fileName 上传响应缺少下载地址" }
    val overwritten = overwrittenFlag() ?: error("$fileName 上传响应缺少覆盖标记")
    check(overwritten) { "$fileName 上传响应未确认覆盖成功" }
    return uploadedId
}

private fun JsonElement?.findDownloadUrl(): String? = when (this) {
    is JsonObject -> get("downloadUrl")
        ?.let { value -> (value as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        ?: listOf("data", "result").firstNotNullOfOrNull { key -> get(key).findDownloadUrl() }
    else -> null
}

private fun ProjectFileMutationResponse.overwrittenFlag(): Boolean? =
    isOverwritten ?: data.findIsOverwritten() ?: result.findIsOverwritten()

private fun JsonElement?.findIsOverwritten(): Boolean? = when (this) {
    is JsonObject -> (get("isOverwritten") as? JsonPrimitive)?.booleanOrNull
        ?: listOf("data", "result").firstNotNullOfOrNull { key -> get(key).findIsOverwritten() }
    else -> null
}
