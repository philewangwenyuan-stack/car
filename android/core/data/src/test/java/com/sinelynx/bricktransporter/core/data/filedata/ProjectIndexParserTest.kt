package com.sinelynx.bricktransporter.core.data.filedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ProjectIndexParserTest {
    @Test
    fun parse_acceptsProjectWithoutMaps() {
        val file = Files.createTempFile("project_index_empty", ".json").toFile().apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "updatedAt":"2",
                  "maps":[],
                  "regions":[],
                  "points":[],
                  "roadNetworks":[],
                  "tasks":""
                }
                """.trimIndent()
            )
        }

        val result = ProjectIndexParser().parse(file)

        assertTrue(result.maps.isEmpty())
        assertTrue(result.points.isEmpty())
        assertTrue(result.regions.isEmpty())
        assertTrue(result.roadNetworks.isEmpty())
    }

    @Test
    fun parse_acceptsStringEncodedScalarsAndAllCollections() {
        val points = (1..9).joinToString(",") { index ->
            """{"pointId":"p$index","name":"P$index","mapId":"map_1","type":"${if (index == 1) "loading" else "unloading"}","x":"$index.5","y":"2","headingRad":"0","elevatorDeviceCode":"","elevatorPointId":"${if (index == 9) "elevator_point_1" else ""}","enabled":"true"}"""
        }
        val json = """
            {
              "projectId":"project_1",
              "updatedAt":"1784636294430",
              "maps":[{"mapId":"map_1","mapName":"一层","floorId":"floor_1","floorName":"一层","alignmentYawDeg":"91.89","rawGridPath":"map_states/map_1/raw_grid","stcmPath":"map_states/map_1/MAP_1.PCD"}],
              "regions":[{"regionId":"r1","name":"禁区","mapId":"map_1","type":"obstacle","enabled":"true","order":"0","direction":"x","speedLimit":"0","headingDeg":"0","startPose":{"x":"0","y":"0","headingRad":"0"},"endPose":{"x":"1","y":"1","headingRad":"0"},"points":[{"x":"0","y":"0","z":"0"}]}],
              "points":[$points],
              "roadNetworks":[{"mapId":"map_1","version":"1","updatedAt":"1784636294000","closed":"false","points":[{"x":"0","y":"0","z":"0"}]}],
              "tasks":""
            }
        """.trimIndent()
        val file = Files.createTempFile("project_index", ".json").toFile().apply { writeText(json) }

        val result = ProjectIndexParser().parse(file)

        assertEquals("project_1", result.projectId)
        assertEquals(1784636294430L, result.updatedAt)
        assertEquals(1, result.maps.size)
        assertEquals("map_states/map_1/MAP_1.PCD", result.maps.single().stcmPath)
        assertEquals(91.89, result.maps.single().alignmentYawDeg, 0.000001)
        assertEquals(9, result.points.size)
        assertTrue(result.points.all { it.enabled })
        assertTrue(result.points.all { it.elevatorDeviceCode.isEmpty() })
        assertEquals("elevator_point_1", result.points.last().elevatorPointId)
        assertEquals(1, result.regions.size)
        assertEquals(1, result.roadNetworks.size)
        assertFalse(result.roadNetworks.single().closed)
        assertNull(result.rawTasks)
    }

    @Test
    fun parse_defaultsMissingMapAlignmentYawToZero() {
        val file = Files.createTempFile("project_index_alignment_default", ".json").toFile().apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "maps":[{
                    "mapId":"map_1",
                    "floorId":"floor_1",
                    "rawGridPath":"map_states/map_1/raw_grid",
                    "stcmPath":"map_states/map_1/map_1.pcd"
                  }]
                }
                """.trimIndent()
            )
        }

        val result = ProjectIndexParser().parse(file)

        assertEquals(0.0, result.maps.single().alignmentYawDeg, 0.0)
    }

    @Test
    fun parse_preservesEmbeddedMapPathsRegardlessOfExtension() {
        val paths = listOf(
            "map_states/map_1/map_1.stcm",
            "map_states/map_2/map_2.pcd",
            "map_states/map_3/map_3.bin",
            "map_states/map_4/map_4",
        )
        val maps = paths.mapIndexed { index, path ->
            """{"mapId":"map_${index + 1}","floorId":"floor_1","rawGridPath":"map_states/map_${index + 1}/raw_grid","stcmPath":"$path"}"""
        }.joinToString(",")
        val file = Files.createTempFile("project_index_legacy_stcm", ".json").toFile().apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "maps":[$maps]
                }
                """.trimIndent(),
            )
        }

        val result = ProjectIndexParser().parse(file)

        assertEquals(paths, result.maps.map { it.stcmPath })
    }

    @Test
    fun parse_rejectsEmptyEmbeddedMapPath() {
        val file = Files.createTempFile("project_index_empty_pcd", ".json").toFile().apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "maps":[{
                    "mapId":"map_1",
                    "floorId":"floor_1",
                    "rawGridPath":"map_states/map_1/raw_grid",
                    "stcmPath":""
                  }]
                }
                """.trimIndent(),
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            ProjectIndexParser().parse(file)
        }
    }

    @Test
    fun parseBundle_streamsProjectAndAndroidTasksTogether() {
        val directory = Files.createTempDirectory("project_index_tasks").toFile()
        val indexFile = directory.resolve("project_index.json").apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "updatedAt":2,
                  "maps":[],
                  "points":[],
                  "regions":[],
                  "roadNetworks":[],
                  "unknown":{"largeIgnoredArray":[1,2,3]},
                  "tasks":[{
                    "projectId":"project_1",
                    "taskId":"task_1",
                    "loadingPoints":[{"pointId":"load_1","mapId":"map_1"}],
                    "unloadingPoints":[{"pointId":"unload_1","mapId":"map_1","repeat":"2"}],
                    "parkingPoints":[{"mapId":"map_1","pointId":"park_1"}],
                    "runSpeed":"0.25"
                  }]
                }
                """.trimIndent()
            )
        }
        directory.resolve("Android").mkdirs()
        directory.resolve("Android/task_index.json").writeText(
            """
            {
              "projectId":"project_1",
              "updatedAt":"3",
              "tasks":[{
                "taskId":"task_1",
                "devices":["device_1","device_2"],
                "startTime":"100",
                "endTime":200,
                "status":"已完成"
              }]
            }
            """.trimIndent()
        )

        val result = ProjectIndexParser().parseBundle(indexFile)

        assertEquals(1, result.tasks.size)
        assertEquals("task_1", result.tasks.single().taskId)
        assertEquals(0.25, result.tasks.single().runSpeed, 0.000001)
        assertEquals(2, result.tasks.single().unloadingPoints.single().repeat)
        assertTrue(result.tasks.single().parkingPoints.isEmpty())
        assertEquals(
            listOf("device_1", "device_2"),
            result.androidTasksById.getValue("task_1").devices,
        )
        assertEquals(100L, result.androidTasksById.getValue("task_1").startTime)
        assertEquals("已完成", result.androidTasksById.getValue("task_1").status)
    }

    @Test
    fun parseBundle_readsParkingPointElevatorBinding() {
        val directory = Files.createTempDirectory("project_index_parking_elevator").toFile()
        val indexFile = directory.resolve("project_index.json").apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "maps":[],
                  "points":[],
                  "tasks":[{
                    "projectId":"project_1",
                    "taskId":"task_1",
                    "loadingPoints":[],
                    "unloadingPoints":[],
                    "parkingPoints":[{
                      "mapId":"map_1",
                      "pointId":"park_1",
                      "elevatorPointId":"elevator_point_1",
                      "elevatorDeviceCode":"elevator_1"
                    }]
                  }]
                }
                """.trimIndent(),
            )
        }

        val result = ProjectIndexParser().parseBundle(indexFile)

        assertEquals(
            "elevator_point_1",
            result.tasks.single().parkingPoints.single().elevatorPointId,
        )
        assertEquals(
            "elevator_1",
            result.tasks.single().parkingPoints.single().elevatorDeviceCode,
        )
    }

    @Test
    fun parse_handlesLargeMapArrayWithoutJsonDom() {
        val mapCount = 5_000
        val maps = (0 until mapCount).joinToString(",") { index ->
            """
            {
              "mapId":"map_$index",
              "mapName":"Map $index",
              "floorId":"floor_${index % 10}",
              "floorName":"Floor ${index % 10}",
              "rawGridPath":"map_states/map_$index/raw_grid",
              "stcmPath":"map_states/map_$index/map_$index.pcd",
              "ignored":["value",{"nested":true}]
            }
            """.trimIndent()
        }
        val file = Files.createTempFile("project_index_large", ".json").toFile().apply {
            writeText(
                """
                {
                  "projectId":"project_large",
                  "updatedAt":10,
                  "maps":[$maps],
                  "points":[],
                  "regions":[],
                  "roadNetworks":[],
                  "tasks":[]
                }
                """.trimIndent()
            )
        }

        val result = ProjectIndexParser().parse(file)

        assertEquals(mapCount, result.maps.size)
        assertEquals("map_0", result.maps.first().mapId)
        assertEquals("map_4999", result.maps.last().mapId)
        assertEquals(4_999, result.maps.last().order)
    }

    @Test
    fun parseGridMetadata_readsYamlOriginResolutionAndPgmSize() {
        val directory = Files.createTempDirectory("grid_metadata").toFile()
        val yaml = directory.resolve("map.yaml").apply {
            writeText("image: map.pgm\nresolution: 0.05\norigin: [-9.05, -5.4, 0.0]\n")
        }
        val pgm = directory.resolve("map.pgm").apply {
            writeText("P2\n# debug fixture\n351 238\n255\n0\n")
        }

        val metadata = parseGridMetadata(yaml, pgm)

        assertEquals(351, metadata.width)
        assertEquals(238, metadata.height)
        assertEquals(0.05, metadata.resolution, 0.000001)
        assertEquals(-9.05, metadata.originX, 0.000001)
        assertEquals(-5.4, metadata.originY, 0.000001)
    }
}
