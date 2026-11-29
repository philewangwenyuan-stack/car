package com.sinelynx.bricktransporter.core.data.common

import com.sinelynx.bricktransporter.core.model.response.common.CommonResourcePaging
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CommonResourcePagingTest {

    @Test
    fun `deserialize common resource paging response`() {
        val response = Json { ignoreUnknownKeys = true }.decodeFromString<CommonResourcePaging>(
            """
            {
              "hasNext": false,
              "hasPrevious": false,
              "pageNumber": 1,
              "pageSize": 10,
              "totalPage": 1,
              "totalElements": 1,
              "data": {
                "items": [
                  {
                    "id": "1eeJVkgE1Hn",
                    "deviceCode": "BH026050539B",
                    "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
                    "modelRegistryId": "1eG9xn6qoxP",
                    "status": "0",
                    "currentUserDeviceCode": null,
                    "useStartAt": null,
                    "createAt": 1787212523000,
                    "updateAt": 1787212523000
                  }
                ],
                "count": 1
              },
              "first": true,
              "last": true,
              "x_ref": { "users": [] }
            }
            """.trimIndent(),
        )

        assertFalse(response.hasNext)
        assertEquals(1, response.pageNumber)
        assertEquals(1, response.totalPage)
        assertEquals(1L, response.totalElements)
        assertEquals(1, response.data.count)
        assertEquals(1, response.data.items.size)
        assertEquals("1eeJVkgE1Hn", response.data.items.single().id)
        assertEquals("BH026050539B", response.data.items.single().deviceCode)
        assertEquals(
            "232d2644-928b-67b4-8252-3a1b8a819ba2",
            response.data.items.single().projectId,
        )
        assertEquals("1eG9xn6qoxP", response.data.items.single().modelRegistryId)
        assertEquals(1787212523000L, response.data.items.single().createAt)
        assertNull(response.data.items.single().currentUserDeviceCode)
        assertNull(response.data.items.single().useStartAt)
    }
}
