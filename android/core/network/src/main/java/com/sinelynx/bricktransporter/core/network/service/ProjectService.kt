package com.sinelynx.bricktransporter.core.network.service

import com.sinelynx.bricktransporter.core.model.request.project.AddFileFolderRequest
import com.sinelynx.bricktransporter.core.model.request.project.DeviceTreeRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileDeleteRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileMutationResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectTreeResponse
import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Query

import com.sinelynx.bricktransporter.core.model.request.project.DeleteFileFolderRequest
import com.sinelynx.bricktransporter.core.model.response.project.DeleteFileFolderResponse

interface ProjectService {
    /** 查询项目完整设备分类树，设备类型由客户端根据稳定字典编码过滤。 */
    @POST("api/app/GetDeviceTreeByType")
    suspend fun getDeviceTreeByType(
        @Header("token") token: String,
        @Body request: DeviceTreeRequest,
    ): DeviceTreeResponse

    @Headers("Accept: text/plain")
    @GET("api/ThirdApi/GetRegionTree")
    suspend fun getRegionTree(
        @Header("token") token: String,
        @Query("ProjectId") projectId: String,
    ): ProjectTreeResponse

    /**
     * 查询项目在文件服务器中的完整目录树。
     *
     * @param token 当前登录凭证，服务端要求使用 token Header。
     * @param request 仅包含项目 ID 的 JSON 请求体。
     * @return 文件目录树响应；业务成功码为 0。
     */
    @POST("api/app/GetAllFileFloderTreeList")
    suspend fun getAllFileFolderTreeList(
        @Header("token") token: String,
        @Body request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse

    /** 查询上传流程使用的项目文档树。 */
    @POST("api/app/GetAllFileDocumentTree")
    suspend fun getAllFileDocumentTree(
        @Header("token") token: String,
        @Body request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse

    /**
     * 分页查询项目真实文件对象及其直接下载地址。
     *
     * @param token 当前登录凭证，服务端要求使用 token Header。
     * @param request 项目 ID、页码和每页数量。
     * @return 文件对象分页响应；业务成功码为 0。
     */
    @POST("api/app/GetFileListByFloder")
    suspend fun getFileListByFolder(
        @Header("token") token: String,
        @Body request: ProjectFileListRequest,
    ): ProjectFileListResponse

    /** 将单个文件上传到指定文件夹。 */
    @Multipart
    @POST("api/app/UploadFileToFolder")
    suspend fun uploadFileToFolder(
        @Header("token") token: String,
        @Part("RegionId") regionId: RequestBody,
        @Part("Overwrite") overwrite: RequestBody,
        @Part file: MultipartBody.Part,
    ): ProjectFileMutationResponse

    /** 软删除指定文件记录。 */
    @POST("api/app/SoftDeleteFile")
    suspend fun softDeleteFile(
        @Header("token") token: String,
        @Body request: ProjectFileDeleteRequest,
    ): ProjectFileMutationResponse

    /** 创建新文件夹。 */
    @POST("api/app/AddFileFolder")
    suspend fun addFileFolder(
        @Header("token") token: String,
        @Body request: AddFileFolderRequest,
    ): ProjectFileMutationResponse

    /** 删除文件夹。 */
    @POST("api/app/DeleteFileFolder")
    suspend fun deleteFileFolder(
        @Header("token") token: String,
        @Body request: DeleteFileFolderRequest,
    ): DeleteFileFolderResponse
}
