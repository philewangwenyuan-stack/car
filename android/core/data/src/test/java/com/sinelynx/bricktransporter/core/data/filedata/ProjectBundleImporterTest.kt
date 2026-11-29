package com.sinelynx.bricktransporter.core.data.filedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files

class ProjectBundleImporterTest {
    @Test
    fun filterAndValidateAvailableMaps_skipsMissingMapAndItsRelatedData() {
        val root = Files.createTempDirectory("project_bundle_partial").toFile()
        root.resolve("map_states/map_f1/raw_grid").apply {
            mkdirs()
            resolve("map.yaml").writeText(
                "image: map.pgm\nresolution: 0.05\norigin: [0.0, 0.0, 0.0]\n",
            )
            resolve("map.pgm").writeText("P2\n10 20\n255\n0\n")
        }
        val indexFile = root.resolve("project_index.json").apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "updatedAt":10,
                  "maps":[
                    {"mapId":"map_b3","mapName":"B3","floorId":"floor_b3","floorName":"B3","rawGridPath":"map_states/map_b3/raw_grid","stcmPath":"map_states/map_b3/map_b3.pcd"},
                    {"mapId":"map_f1","mapName":"F1","floorId":"floor_f1","floorName":"F1","rawGridPath":"map_states/map_f1/raw_grid","stcmPath":"map_states/map_f1/map_f1.pcd"}
                  ],
                  "points":[
                    {"pointId":"p_b3","name":"B3 点位","mapId":"map_b3","type":"loading","x":0,"y":0,"headingRad":0,"enabled":true},
                    {"pointId":"p_f1","name":"F1 点位","mapId":"map_f1","type":"loading","x":0,"y":0,"headingRad":0,"enabled":true}
                  ],
                  "regions":[
                    {"regionId":"r_b3","name":"B3 区域","mapId":"map_b3","type":"obstacle","enabled":true,"order":0,"points":[]},
                    {"regionId":"r_f1","name":"F1 区域","mapId":"map_f1","type":"obstacle","enabled":true,"order":0,"points":[]}
                  ],
                  "roadNetworks":[
                    {"mapId":"map_b3","version":1,"updatedAt":10,"closed":false,"points":[]},
                    {"mapId":"map_f1","version":1,"updatedAt":10,"closed":false,"points":[]}
                  ]
                }
                """.trimIndent(),
            )
        }

        val result = ProjectIndexParser().parse(indexFile).filterAndValidateAvailableMaps(root)

        assertEquals(listOf("map_f1"), result.maps.map { it.mapId })
        assertEquals(listOf("p_f1"), result.points.map { it.pointId })
        assertEquals(listOf("r_f1"), result.regions.map { it.regionId })
        assertEquals(listOf("map_f1"), result.roadNetworks.map { it.mapId })
    }

    @Test
    fun filterAndValidateAvailableMaps_rejectsExistingButDamagedGridDirectory() {
        val root = Files.createTempDirectory("project_bundle_damaged").toFile()
        root.resolve("map_states/map_f1/raw_grid").mkdirs()
        val indexFile = root.resolve("project_index.json").apply {
            writeText(
                """
                {
                  "projectId":"project_1",
                  "maps":[
                    {"mapId":"map_f1","mapName":"F1","floorId":"floor_f1","floorName":"F1","rawGridPath":"map_states/map_f1/raw_grid","stcmPath":"map_states/map_f1/map_f1.pcd"}
                  ]
                }
                """.trimIndent(),
            )
        }
        val index = ProjectIndexParser().parse(indexFile)

        assertThrows(IllegalArgumentException::class.java) {
            index.filterAndValidateAvailableMaps(root)
        }
    }
}
