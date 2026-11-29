package com.sinelynx.bricktransporter.core.network.datasource.project

import com.sinelynx.bricktransporter.core.model.request.project.AddFileFolderRequest
import com.sinelynx.bricktransporter.core.model.request.project.DeviceTreeRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileDeleteRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.MapListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileMutationResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectTreeResponse
import com.sinelynx.bricktransporter.core.network.datasource.base.NetworkDataSource
import okhttp3.MultipartBody
import okhttp3.RequestBody

import com.sinelynx.bricktransporter.core.model.request.project.DeleteFileFolderRequest
import com.sinelynx.bricktransporter.core.model.response.project.DeleteFileFolderResponse
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeResponse

interface ProjectNetworkDataSource : NetworkDataSource {
    suspend fun getDeviceTreeByType(
        token: String,
        request: DeviceTreeRequest,
    ): DeviceTreeResponse = throw UnsupportedOperationException("当前数据源不支持项目设备树")

    suspend fun getRegionTree(token: String, projectId: String): ProjectTreeResponse
    suspend fun getMapList(token: String, projectId: String): MapListResponse

    /**
     * 查询项目文件目录树。
     *
     * @param token 当前登录凭证。
     * @param request 项目目录树请求。
     * @return 服务端目录树响应。
     */
    suspend fun getAllFileFolderTreeList(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse

    /**
     * 分页查询项目真实文件对象。
     *
     * @param token 当前登录凭证。
     * @param request 项目文件分页请求。
     * @return 服务端文件分页响应。
     */
    suspend fun getFileListByFolder(
        token: String,
        request: ProjectFileListRequest,
    ): ProjectFileListResponse

    suspend fun getAllFileDocumentTree(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse = throw UnsupportedOperationException("当前数据源不支持项目文档树")

    suspend fun uploadFileToFolder(
        token: String,
        regionId: RequestBody,
        overwrite: RequestBody,
        file: MultipartBody.Part,
    ): ProjectFileMutationResponse = throw UnsupportedOperationException("当前数据源不支持文件上传")

    suspend fun softDeleteFile(
        token: String,
        request: ProjectFileDeleteRequest,
    ): ProjectFileMutationResponse = throw UnsupportedOperationException("当前数据源不支持文件软删除")

    suspend fun addFileFolder(
        token: String,
        request: AddFileFolderRequest,
    ): ProjectFileMutationResponse = throw UnsupportedOperationException("当前数据源不支持创建文件夹")

    suspend fun deleteFileFolder(
        token: String,
        request: DeleteFileFolderRequest,
    ): DeleteFileFolderResponse = throw UnsupportedOperationException("当前数据源不支持删除文件夹")
}
