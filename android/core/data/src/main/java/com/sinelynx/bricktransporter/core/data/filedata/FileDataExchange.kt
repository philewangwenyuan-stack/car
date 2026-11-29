package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import com.sinelynx.bricktransporter.core.model.response.project.ProjectRemoteFile
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import com.sinelynx.bricktransporter.core.network.di.ProjectFileDownloadQualifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.file.Files
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 封装项目文件目录查询、文件对象分页查询和文件内容下载能力。
 *
 * 该接口不额外请求下载地址。下载 URL 直接取自项目文件对象分页响应。
 */
interface FileDataExchange {
    /**
     * 查询项目文件目录树。
     *
     * @param token 当前登录 Token，必须非空。
     * @param projectId 当前项目 ID，必须非空。
     * @return 成功时返回全部根节点；网络异常或业务状态码非 0 时返回失败结果。
     */
    suspend fun getProjectFileTree(
        token: String,
        projectId: String,
    ): Result<List<ProjectFileTreeNode>>

    /**
     * 分页读取项目全部真实文件对象。
     *
     * @param token 当前登录 Token，必须非空。
     * @param projectId 当前项目 ID，必须非空。
     * @return 成功时返回完整文件列表；任一页失败或分页响应不完整时返回失败结果。
     */
    suspend fun getAllProjectFiles(
        token: String,
        projectId: String,
    ): Result<List<ProjectRemoteFile>>

    /**
     * 分页读取指定文件夹内的文件对象。
     *
     * @param token 当前登录 Token，必须非空。
     * @param projectId 当前项目 ID，必须非空。
     * @param regionId 文件夹主记录 ID，必须非空。
     * @param fileFullName 可选的完整文件名过滤条件。
     * @return 成功时返回该文件夹当前有效文件；分页或业务失败时返回失败结果。
     */
    suspend fun getFolderFiles(
        token: String,
        projectId: String,
        regionId: String,
        fileFullName: String? = null,
    ): Result<List<ProjectRemoteFile>>

    /**
     * 将远程文件流式写入指定目标文件。
     *
     * 此方法在 IO 线程执行，先写入同目录 `.part` 文件，完成且长度校验通过后再替换目标文件。
     *
     * @param downloadUrl 文件对象直接返回的 HTTP 或 HTTPS 下载地址。
     * @param targetFile 本地目标文件，调用方必须保证其位于受控项目暂存目录。
     * @return 成功时返回写入字节数；HTTP、读写或长度校验失败时返回失败结果。
     */
    suspend fun downloadFile(
        downloadUrl: String,
        targetFile: File,
    ): Result<Long>
}

/** 使用 Retrofit 查询元数据、使用独立 OkHttpClient 流式下载项目文件。 */
@Singleton
class FileDataExchangeImpl @Inject constructor(
    private val projectNetworkDataSource: ProjectNetworkDataSource,
    @param:ProjectFileDownloadQualifier private val downloadClient: OkHttpClient,
) : FileDataExchange {
    override suspend fun getProjectFileTree(
        token: String,
        projectId: String,
    ): Result<List<ProjectFileTreeNode>> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            val response = projectNetworkDataSource.getAllFileFolderTreeList(
                token = token,
                request = ProjectFileTreeRequest(projectId.trim()),
            )
            check(response.isSucceeded) {
                response.message?.takeIf(String::isNotBlank) ?: "项目文件目录树查询失败"
            }
            response.data
        }.rethrowCancellation()
    }

    override suspend fun getAllProjectFiles(
        token: String,
        projectId: String,
    ): Result<List<ProjectRemoteFile>> = withContext(Dispatchers.IO) {
        getPagedFiles(token, projectId, regionId = null, fileFullName = null)
    }

    override suspend fun getFolderFiles(
        token: String,
        projectId: String,
        regionId: String,
        fileFullName: String?,
    ): Result<List<ProjectRemoteFile>> = withContext(Dispatchers.IO) {
        require(regionId.isNotBlank()) { "文件夹 ID 不能为空" }
        getPagedFiles(token, projectId, regionId.trim(), fileFullName?.trim()?.takeIf(String::isNotEmpty))
    }

    /** 在 IO 调用方中执行文件列表分页，任一页不完整时整体失败。 */
    private suspend fun getPagedFiles(
        token: String,
        projectId: String,
        regionId: String?,
        fileFullName: String?,
    ): Result<List<ProjectRemoteFile>> =
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            val files = mutableListOf<ProjectRemoteFile>()
            var pageIndex = 1
            var totalRows: Int
            do {
                val response = projectNetworkDataSource.getFileListByFolder(
                    token = token,
                    request = ProjectFileListRequest(
                        projectId = projectId.trim(),
                        regionId = regionId,
                        pageIndex = pageIndex,
                        pageSize = FILE_PAGE_SIZE,
                        fileFullName = fileFullName,
                    ),
                )
                check(response.isSucceeded) {
                    response.message?.takeIf(String::isNotBlank) ?: "项目文件列表查询失败"
                }
                val page = requireNotNull(response.data) { "项目文件列表响应为空" }
                totalRows = page.totalRows.coerceAtLeast(0)
                check(page.dataList.isNotEmpty() || files.size >= totalRows) {
                    "项目文件分页提前结束：已读取 ${files.size} 个，共 $totalRows 个"
                }
                files += page.dataList
                pageIndex += 1
                check(pageIndex <= MAX_PAGE_COUNT) { "项目文件分页数量异常" }
            } while (files.size < totalRows)
            files.distinctBy(ProjectRemoteFile::id)
        }.rethrowCancellation()

    override suspend fun downloadFile(
        downloadUrl: String,
        targetFile: File,
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedUrl = downloadUrl.trim()
            require(normalizedUrl.startsWith("http://") || normalizedUrl.startsWith("https://")) {
                "文件下载地址不是 HTTP(S) URL"
            }
            targetFile.parentFile?.let { parent ->
                check(parent.isDirectory || parent.mkdirs()) { "无法创建文件目录：${parent.path}" }
            }
            val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
            partFile.delete()
            val request = Request.Builder().url(normalizedUrl).get().build()
            try {
                downloadClient.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "文件下载失败：HTTP ${response.code}" }
                    val body = requireNotNull(response.body) { "文件下载响应体为空" }
                    val expectedLength = body.contentLength()
                    val actualLength = body.byteStream().use { input ->
                        partFile.outputStream().buffered().use { output -> input.copyTo(output) }
                    }
                    check(expectedLength < 0 || actualLength == expectedLength) {
                        "文件下载长度不完整：期望 $expectedLength 字节，实际 $actualLength 字节"
                    }
                    try {
                        Files.move(
                            partFile.toPath(),
                            targetFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE,
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(
                            partFile.toPath(),
                            targetFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                    actualLength
                }
            } finally {
                partFile.delete()
            }
        }.rethrowCancellation()
    }

    private companion object {
        const val FILE_PAGE_SIZE = 1_000
        const val MAX_PAGE_COUNT = 10_000
    }
}

/** 保证协程取消不会被包装为普通 Result.failure。 */
private fun <T> Result<T>.rethrowCancellation(): Result<T> = onFailure { throwable ->
    if (throwable is CancellationException) throw throwable
}
