package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectFileResponsesTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun decodeTree_acceptsNullableChildrenAndServerFieldSpelling() {
        val response = json.decodeFromString<ProjectFileTreeResponse>(
            """
            {
              "code":0,
              "msg":"查询成功",
              "data":[{
                "projectId":"project",
                "name":"TileCarrierProject",
                "key":"root",
                "fileFloderType":0,
                "children":[{
                  "name":"project_index.json",
                  "key":"file-id",
                  "id":"file-id",
                  "fileFloderType":1,
                  "filePath":"DataUser/UploadFile/project_index.json",
                  "children":null
                }],
                "id":"root"
              }]
            }
            """.trimIndent()
        )

        assertTrue(response.isSucceeded)
        val file = response.data.single().children.orEmpty().single()
        assertEquals(1, file.fileFolderType)
        assertEquals("file-id", file.id)
        assertNull(file.children)
    }

    @Test
    fun decodeDocumentTree_usesTypeWhenFileFloderTypeIsMissing() {
        val response = json.decodeFromString<ProjectFileTreeResponse>(
            """
            {
              "code":0,
              "data":[{
                "name":"map_1",
                "type":3,
                "children":[{
                  "name":"map.pgm",
                  "type":5,
                  "children":[],
                  "id":"file-id"
                }],
                "id":"map-dir"
              }]
            }
            """.trimIndent()
        )

        val directory = response.data.single()
        val file = directory.children.orEmpty().single()
        assertTrue(directory.isDirectoryNode)
        assertTrue(file.isFileNode)
        assertEquals(0, file.fileFolderType)
    }

    @Test
    fun decodeFileList_readsDirectDownloadUrl() {
        val response = json.decodeFromString<ProjectFileListResponse>(
            """
            {
              "code":0,
              "msg":"查询成功",
              "data":{
                "totalRows":1,
                "dataList":[{
                  "id":"file-id",
                  "projectId":"project",
                  "fileName":"project_index.json",
                  "filePath":"DataUser/UploadFile/project_index.json",
                  "downloadUrl":"http://files.example/project_index.json",
                  "regionId":"root"
                }]
              }
            }
            """.trimIndent()
        )

        assertTrue(response.isSucceeded)
        assertEquals(1, response.data?.totalRows)
        assertEquals(
            "http://files.example/project_index.json",
            response.data?.dataList?.single()?.downloadUrl,
        )
    }
}
