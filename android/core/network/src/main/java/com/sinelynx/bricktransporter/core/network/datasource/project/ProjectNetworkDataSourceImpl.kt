package com.sinelynx.bricktransporter.core.network.datasource.project

import com.sinelynx.bricktransporter.core.model.request.project.AddFileFolderRequest
import com.sinelynx.bricktransporter.core.model.request.project.DeviceTreeRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileDeleteRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.MapListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileMutationResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectTreeResponse
import com.sinelynx.bricktransporter.core.network.base.BaseNetworkDataSource
import com.sinelynx.bricktransporter.core.network.service.ProjectService
import javax.inject.Inject
import okhttp3.MultipartBody
import okhttp3.RequestBody

import com.sinelynx.bricktransporter.core.model.request.project.DeleteFileFolderRequest
import com.sinelynx.bricktransporter.core.model.response.project.DeleteFileFolderResponse

class ProjectNetworkDataSourceImpl @Inject constructor(
    private val projectService: ProjectService,
) : BaseNetworkDataSource(), ProjectNetworkDataSource {
    override suspend fun getDeviceTreeByType(
        token: String,
        request: DeviceTreeRequest,
    ): DeviceTreeResponse = projectService.getDeviceTreeByType(token, request)

    override suspend fun getRegionTree(token: String, projectId: String): ProjectTreeResponse {
        return projectService.getRegionTree(token, projectId)
    }

    override suspend fun getMapList(token: String, projectId: String): MapListResponse {
        // 空方法占位，目前直接返回空列表的成功响应，方便后续对接映射与文件服务器拉取逻辑
        return MapListResponse(code = 0, message = "SUCCESS", data = emptyList())
    }

    override suspend fun getAllFileFolderTreeList(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse = projectService.getAllFileFolderTreeList(token, request)

    override suspend fun getFileListByFolder(
        token: String,
        request: ProjectFileListRequest,
    ): ProjectFileListResponse = projectService.getFileListByFolder(token, request)

    override suspend fun getAllFileDocumentTree(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse = projectService.getAllFileDocumentTree(token, request)

    override suspend fun uploadFileToFolder(
        token: String,
        regionId: RequestBody,
        overwrite: RequestBody,
        file: MultipartBody.Part,
    ): ProjectFileMutationResponse = projectService.uploadFileToFolder(token, regionId, overwrite, file)

    override suspend fun softDeleteFile(
        token: String,
        request: ProjectFileDeleteRequest,
    ): ProjectFileMutationResponse = projectService.softDeleteFile(token, request)

    override suspend fun addFileFolder(
        token: String,
        request: AddFileFolderRequest,
    ): ProjectFileMutationResponse = projectService.addFileFolder(token, request)

    override suspend fun deleteFileFolder(
        token: String,
        request: DeleteFileFolderRequest,
    ): DeleteFileFolderResponse = projectService.deleteFileFolder(token, request)
}
