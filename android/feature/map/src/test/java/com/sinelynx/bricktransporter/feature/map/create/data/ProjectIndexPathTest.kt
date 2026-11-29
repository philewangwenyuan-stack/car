package com.sinelynx.bricktransporter.feature.map.create.data

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.TaskPointData
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapGeo
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1UiState
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.containsWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.step1.initialRelocalizationPose
import com.sinelynx.bricktransporter.feature.map.create.step3.CreateMapStep3SettingType
import com.sinelynx.bricktransporter.feature.map.create.step3.CreateMapStep3UiState
import com.sinelynx.bricktransporter.feature.map.create.step3.CreateMapRoadPathHistorySnapshot
import com.sinelynx.bricktransporter.feature.map.create.step3.clampStep3MapPan
import com.sinelynx.bricktransporter.feature.map.create.step3.fitTransform
import com.sinelynx.bricktransporter.feature.map.create.step3.isElevatorPointReferenced
import com.sinelynx.bricktransporter.feature.map.create.step3.pointDirectionEnd
import com.sinelynx.bricktransporter.feature.map.create.step3.resetRoadPathState
import com.sinelynx.bricktransporter.feature.map.create.step3.screenToImage
import com.sinelynx.bricktransporter.feature.map.create.step3.sliderPositionToHeading
import com.sinelynx.bricktransporter.feature.map.create.step3.updateStep3Viewport
import com.sinelynx.bricktransporter.feature.map.create.step3.validatePointAssociations
import kotlin.math.PI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectIndexPathTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun defaultPcdPath_followsEmbeddedConvention() {
        assertEquals(
            "map_states/map_20260729/map_20260729.pcd",
            defaultPcdPath("map_20260729"),
        )
    }

    @Test
    fun everyPoint_writesElevatorDeviceCodeAndHeading() {
        val loading = point(CreateMapPointType.BRICK_PICKUP, "").toJson("map_1")
        val unloading = point(CreateMapPointType.BRICK_DROPOFF, "").toJson("map_1")
        val elevatorPoint = point(CreateMapPointType.ELEVATOR, "ELEVATOR-01")
        val parkingPoint = point(
            type = CreateMapPointType.PARKING,
            elevatorPointId = elevatorPoint.id,
        )
        val elevator = elevatorPoint.toJson("map_1")
        val parking = parkingPoint.toJson("map_1")

        listOf(loading, unloading, elevator, parking).forEach { json ->
            assertNotNull(json["elevatorDeviceCode"])
            assertNotNull(json["elevatorPointId"])
        }
        assertEquals("", loading.getValue("elevatorDeviceCode").toString().trim('"'))
        assertEquals("", unloading.getValue("elevatorDeviceCode").toString().trim('"'))
        assertEquals("elevator", elevator.getValue("type").toString().trim('"'))
        assertEquals("D1", elevator.getValue("name").toString().trim('"'))
        assertEquals("ELEVATOR-01", elevator.getValue("elevatorDeviceCode").toString().trim('"'))
        assertEquals("", elevator.getValue("elevatorPointId").toString().trim('"'))
        assertEquals("", parking.getValue("elevatorDeviceCode").toString().trim('"'))
        assertEquals(elevatorPoint.id, parking.getValue("elevatorPointId").toString().trim('"'))
        assertEquals(
            PI / 2.0,
            parking.getValue("headingRad").toString().trim('"').toDouble(),
            0.000001,
        )
    }

    @Test
    fun pointTypes_keepStep3DisplayOrderAndStablePrefixes() {
        assertEquals(
            listOf(
                CreateMapPointType.BRICK_PICKUP,
                CreateMapPointType.BRICK_DROPOFF,
                CreateMapPointType.ELEVATOR,
                CreateMapPointType.PARKING,
            ),
            CreateMapPointType.entries,
        )
        assertEquals("D", CreateMapPointType.ELEVATOR.namePrefix)
        assertEquals("C", CreateMapPointType.PARKING.namePrefix)
        assertEquals(12, inferPointSequence(CreateMapPointType.ELEVATOR, "D12"))
        assertEquals(0, inferPointSequence(CreateMapPointType.ELEVATOR, "C12"))
        assertEquals(12, inferPointSequence(CreateMapPointType.PARKING, "C12"))
    }

    @Test
    fun mqttElevatorPoint_isRestoredAsCreateMapElevatorPoint() {
        val restored = listOf(
            TaskPointData(
                pointId = "elevator_1",
                name = "D1",
                type = "elevator",
                mapId = "map_1",
                x = 1.25,
                y = 2.5,
                headingDeg = 90.0,
            )
        ).toCreateMapRecordedPoints().single()

        assertEquals(CreateMapPointType.ELEVATOR, restored.type)
        assertEquals("D1", restored.name)
        assertEquals(1, restored.sequence)
        assertEquals(90f, restored.pose.headingDeg)
    }

    @Test
    fun pointSaveValidation_requiresElevatorDeviceAndParkingElevatorPoint() {
        val loadingState = CreateMapStep3UiState(
            selectedSetting = CreateMapStep3SettingType.POINT,
            selectedPointType = CreateMapPointType.BRICK_PICKUP,
            pendingPointPosition = MapWorldPoint(1f, 2f),
        )
        val elevatorPoint = point(CreateMapPointType.ELEVATOR, "ELEVATOR-01")
        val elevatorState = loadingState.copy(
            selectedPointType = CreateMapPointType.ELEVATOR,
            availableElevatorDeviceCodes = listOf("ELEVATOR-01"),
        )
        val parkingState = loadingState.copy(
            selectedPointType = CreateMapPointType.PARKING,
            draft = testDraft(listOf(elevatorPoint)),
        )

        assertTrue(loadingState.canSavePendingPoint)
        assertFalse(loadingState.copy(pendingPointPosition = null).canSavePendingPoint)
        assertFalse(elevatorState.canSavePendingPoint)
        assertFalse(elevatorState.copy(selectedElevatorDeviceCode = "UNKNOWN").canSavePendingPoint)
        assertTrue(elevatorState.copy(selectedElevatorDeviceCode = "ELEVATOR-01").canSavePendingPoint)
        assertFalse(parkingState.canSavePendingPoint)
        assertFalse(parkingState.copy(selectedElevatorPointId = "UNKNOWN").canSavePendingPoint)
        assertTrue(parkingState.copy(selectedElevatorPointId = elevatorPoint.id).canSavePendingPoint)
    }

    @Test
    fun pointAssociationValidation_rejectsIncompleteRelationsAndProtectsReferencedElevator() {
        val elevatorPoint = point(CreateMapPointType.ELEVATOR, "ELEVATOR-01")
        val parkingPoint = point(
            type = CreateMapPointType.PARKING,
            elevatorPointId = elevatorPoint.id,
        )

        assertEquals(null, validatePointAssociations(listOf(elevatorPoint, parkingPoint)))
        assertTrue(isElevatorPointReferenced(listOf(elevatorPoint, parkingPoint), elevatorPoint.id))
        assertEquals(
            "泊车点 C1 未关联电梯点",
            validatePointAssociations(listOf(elevatorPoint, point(CreateMapPointType.PARKING))),
        )
        assertEquals(
            "电梯点 D1 未关联电梯",
            validatePointAssociations(listOf(point(CreateMapPointType.ELEVATOR))),
        )
    }

    @Test
    fun roadPathSaveValidation_requiresTwoPointsAndPositiveMeterWidth() {
        val onePoint = CreateMapStep3UiState(
            editingRoadCenterLine = listOf(MapWorldPoint(0f, 0f)),
            editingRoadWidthText = "1.0",
        )

        assertFalse(onePoint.canSaveRoadPath)
        assertTrue(onePoint.copy(editingRoadCenterLine = listOf(MapWorldPoint(0f, 0f), MapWorldPoint(1f, 0f))).canSaveRoadPath)
        assertFalse(onePoint.copy(editingRoadCenterLine = listOf(MapWorldPoint(0f, 0f), MapWorldPoint(1f, 0f)), editingRoadWidthText = "0").canSaveRoadPath)
    }

    @Test
    fun roadPathReset_alwaysClearsPointsAndRestoresOneMeterAsSingleUndoStep() {
        val existingUndo = CreateMapRoadPathHistorySnapshot(
            points = listOf(MapWorldPoint(-1f, 0f), MapWorldPoint(0f, 0f)),
            widthText = "1.5",
        )
        val state = CreateMapStep3UiState(
            editingRoadCenterLine = listOf(MapWorldPoint(0f, 0f), MapWorldPoint(2f, 0f)),
            editingRoadWidthText = "2.5",
            roadPathUndoHistory = listOf(existingUndo),
            roadPathRedoHistory = listOf(existingUndo),
        )

        val reset = state.resetRoadPathState()

        assertTrue(reset.editingRoadCenterLine.isEmpty())
        assertEquals("1.0", reset.editingRoadWidthText)
        assertFalse(reset.canSaveRoadPath)
        assertEquals(2, reset.roadPathUndoHistory.size)
        assertEquals(state.editingRoadCenterLine, reset.roadPathUndoHistory.last().points)
        assertEquals("2.5", reset.roadPathUndoHistory.last().widthText)
        assertTrue(reset.roadPathRedoHistory.isEmpty())

        val repeatedReset = reset.resetRoadPathState()
        assertEquals(reset.roadPathUndoHistory, repeatedReset.roadPathUndoHistory)
        assertTrue(repeatedReset.roadPathRedoHistory.isEmpty())
    }

    @Test
    fun pointDirectionAndSlider_followMapCoordinateConvention() {
        val center = Offset(100f, 100f)

        assertEquals(Offset(120f, 100f), pointDirectionEnd(center, 0f, 20f))
        assertEquals(100f, pointDirectionEnd(center, 90f, 20f).x, 0.0001f)
        assertEquals(80f, pointDirectionEnd(center, 90f, 20f).y, 0.0001f)
        assertEquals(Offset(80f, 100f), pointDirectionEnd(center, 180f, 20f))
        assertEquals(100f, pointDirectionEnd(center, -90f, 20f).x, 0.0001f)
        assertEquals(120f, pointDirectionEnd(center, -90f, 20f).y, 0.0001f)

        assertEquals(-180f, sliderPositionToHeading(0f, 120f))
        assertEquals(0f, sliderPositionToHeading(60f, 120f))
        assertEquals(180f, sliderPositionToHeading(120f, 120f))
    }

    @Test
    fun step3Viewport_keepsGestureCentroidStableWhileZooming() {
        val centroid = Offset(200f, 200f)
        val viewport = updateStep3Viewport(
            zoom = 1f,
            pan = Offset.Zero,
            centroid = centroid,
            panChange = Offset.Zero,
            zoomChange = 2f,
            viewportSize = IntSize(400, 400),
            bitmapWidth = 400,
            bitmapHeight = 400,
        )
        val fit = fitTransform(Size(400f, 400f), 400, 400, viewport.zoom, viewport.pan)
        val screenPoint = fit.offset + Offset(200f * fit.scale, 200f * fit.scale)

        assertEquals(2f, viewport.zoom)
        assertEquals(centroid.x, screenPoint.x, 0.0001f)
        assertEquals(centroid.y, screenPoint.y, 0.0001f)
    }

    @Test
    fun step3Viewport_limitsZoomAndMapPan() {
        val viewportSize = IntSize(400, 400)
        val maximum = updateStep3Viewport(
            zoom = 1f,
            pan = Offset.Zero,
            centroid = Offset(200f, 200f),
            panChange = Offset.Zero,
            zoomChange = 10f,
            viewportSize = viewportSize,
            bitmapWidth = 400,
            bitmapHeight = 400,
        )
        val minimum = updateStep3Viewport(
            zoom = 1f,
            pan = Offset.Zero,
            centroid = Offset(200f, 200f),
            panChange = Offset.Zero,
            zoomChange = 0.01f,
            viewportSize = viewportSize,
            bitmapWidth = 400,
            bitmapHeight = 400,
        )
        val positive = clampStep3MapPan(Offset(10_000f, 10_000f), 2f, viewportSize, 400, 400)
        val negative = clampStep3MapPan(Offset(-10_000f, -10_000f), 2f, viewportSize, 400, 400)

        assertEquals(3f, maximum.zoom)
        assertEquals(0.5f, minimum.zoom)
        assertEquals(Offset(32f, 32f), positive)
        assertEquals(Offset(-432f, -432f), negative)
    }

    @Test
    fun step3ScreenToImage_reversesZoomedAndPannedTransform() {
        val imagePoint = Offset(80f, 40f)
        val canvasSize = IntSize(400, 400)
        val zoom = 2f
        val pan = Offset(-100f, -50f)
        val fit = fitTransform(Size(400f, 400f), 200, 100, zoom, pan)
        val screenPoint = fit.offset + imagePoint * fit.scale

        val restored = screenToImage(screenPoint, 200, 100, canvasSize, zoom, pan)

        assertNotNull(restored)
        assertEquals(imagePoint.x, restored!!.x, 0.0001f)
        assertEquals(imagePoint.y, restored.y, 0.0001f)
    }

    @Test
    fun mergeAndWrite_preservesUploadedAlignmentYaw() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("merge_map_alignment").toFile()
        try {
            val bundle = alignmentBundle(root, existingAlignment = "91.89")

            val file = ProjectIndexEditor(PgmMapDecoder()).mergeAndWrite(
                bundle = bundle,
                draft = bundle.draft,
                mapName = "B3",
            ).getOrThrow()

            assertEquals("91.89", file.readFirstMap()["alignmentYawDeg"]!!.jsonPrimitive.content)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeAndWrite_preservesExistingAlignmentWhenArgumentIsNull() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("preserve_map_alignment").toFile()
        try {
            val bundle = alignmentBundle(root, existingAlignment = "45.5")

            val file = ProjectIndexEditor(PgmMapDecoder()).mergeAndWrite(
                bundle = bundle,
                draft = bundle.draft,
                mapName = "B3",
            ).getOrThrow()

            assertEquals("45.5", file.readFirstMap()["alignmentYawDeg"]!!.jsonPrimitive.content)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeAndWrite_persistsRoadCenterLineWidthAndAdjustedBoundary() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("persist_road_path").toFile()
        try {
            val bundle = alignmentBundle(root, existingAlignment = null)
            val centerLine = listOf(MapWorldPoint(0f, 0f), MapWorldPoint(2f, 0f))
            val boundary = listOf(
                MapWorldPoint(0f, 0.5f),
                MapWorldPoint(2f, 0.5f),
                MapWorldPoint(2.1f, -0.5f),
                MapWorldPoint(0f, -0.5f),
            )

            val file = ProjectIndexEditor(PgmMapDecoder()).mergeAndWrite(
                bundle = bundle,
                draft = bundle.draft.copy(
                    roadCenterLine = centerLine,
                    roadWidthM = 1f,
                    roadPolygon = boundary,
                ),
                mapName = "B3",
            ).getOrThrow()

            val road = file.readFirstRoad()
            assertEquals("1.0", road["widthM"]!!.jsonPrimitive.content)
            assertEquals(2, (road["centerLine"] as JsonArray).size)
            assertEquals(4, (road["points"] as JsonArray).size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rebaseForPublish_preservesLatestOtherMapDataWithoutDecodingRaster() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("rebase_map_publish").toFile()
        try {
            val base = alignmentBundle(root, existingAlignment = null)
            val secondMap = mapJson("map_2", "旧二层")
            val baseWithTwoMaps = base.copy(
                originalJson = JsonObject(
                    base.originalJson + ("maps" to JsonArray(
                        base.originalJson["maps"]!!.jsonArray + secondMap,
                    )),
                ),
            )
            val latestSecondMap = JsonObject(secondMap + ("mapName" to JsonPrimitive("云端新二层")))
            java.io.File(root, "project_index.json").writeText(
                JsonObject(
                    baseWithTwoMaps.originalJson + mapOf(
                        "maps" to JsonArray(listOf(mapJson("map_1", "云端一层"), latestSecondMap)),
                        "serverExtension" to JsonPrimitive("keep-me"),
                    ),
                ).toString(),
            )
            val editor = ProjectIndexEditor(PgmMapDecoder())

            val rebased = editor.rebaseForPublish(root, baseWithTwoMaps).getOrThrow()
            val published = editor.mergeAndWrite(rebased, rebased.draft, "本机一层").getOrThrow()
            val result = json.parseToJsonElement(published.readText()).jsonObject
            val maps = result["maps"]!!.jsonArray.map(JsonElement::jsonObject)

            assertEquals("本机一层", maps.single { it["mapId"]!!.jsonPrimitive.content == "map_1" }["mapName"]!!.jsonPrimitive.content)
            assertEquals("云端新二层", maps.single { it["mapId"]!!.jsonPrimitive.content == "map_2" }["mapName"]!!.jsonPrimitive.content)
            assertEquals("keep-me", result["serverExtension"]!!.jsonPrimitive.content)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rebaseForPublish_rejectsAddedOrRemovedRemoteMaps() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("rebase_map_conflict").toFile()
        try {
            val base = alignmentBundle(root, existingAlignment = null)
            val editor = ProjectIndexEditor(PgmMapDecoder())
            java.io.File(root, "project_index.json").writeText(
                JsonObject(
                    base.originalJson + ("maps" to JsonArray(listOf(
                        mapJson("map_1", "一层"),
                        mapJson("map_2", "二层"),
                    ))),
                ).toString(),
            )

            assertTrue(editor.rebaseForPublish(root, base).exceptionOrNull() is ProjectMapSetConflictException)

            java.io.File(root, "project_index.json").writeText(
                JsonObject(base.originalJson + ("maps" to JsonArray(emptyList()))).toString(),
            )
            assertTrue(editor.rebaseForPublish(root, base).exceptionOrNull() is ProjectMapSetConflictException)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun addUploadedMapAndWrite_addsBasicMapOnlyAndRejectsDuplicate() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("add_uploaded_map").toFile()
        try {
            java.io.File(root, "project_index.json").writeText(
                """{"projectId":"project_1","maps":[],"points":[],"regions":[],"roadNetworks":[]}""",
            )
            java.io.File(root, "map_states/map_1/raw_grid").apply { mkdirs() }
                .resolve("map.yaml").writeText("resolution: 0.05")
            val editor = ProjectIndexEditor(PgmMapDecoder())

            val file = editor.addUploadedMapAndWrite(
                workspaceRoot = root,
                mapId = "map_1",
                mapName = "设备地图",
                floorId = "floor_1",
                floorName = "一层",
                alignmentYawDeg = 91.8732,
            ).getOrThrow()

            val jsonRoot = json.parseToJsonElement(file.readText()).jsonObject
            val map = jsonRoot["maps"]!!.jsonArray.single().jsonObject
            assertEquals("map_1", map["mapId"]!!.jsonPrimitive.content)
            assertEquals("floor_1", map["floorId"]!!.jsonPrimitive.content)
            assertEquals("map_states/map_1/map_1.pcd", map["stcmPath"]!!.jsonPrimitive.content)
            assertEquals("91.8732", map["alignmentYawDeg"]!!.jsonPrimitive.content)
            assertEquals(0, jsonRoot["points"]!!.jsonArray.size)
            assertEquals(0, jsonRoot["regions"]!!.jsonArray.size)
            assertEquals(0, jsonRoot["roadNetworks"]!!.jsonArray.size)

            assertTrue(
                editor.addUploadedMapAndWrite(
                    root,
                    "map_1",
                    "重复地图",
                    "floor_1",
                    "一层",
                    null,
                ).isFailure,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeAndWrite_preservesEmbeddedMapPathsRegardlessOfExtension() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("merge_embedded_map_paths").toFile()
        try {
            listOf("map_1.stcm", "map_1.bin", "map_1").forEach { fileName ->
                val path = "map_states/map_1/$fileName"
                val base = alignmentBundle(root, existingAlignment = null)
                val map = JsonObject(base.originalJson["maps"]!!.jsonArray.single().jsonObject +
                    ("stcmPath" to JsonPrimitive(path)))
                val bundle = base.copy(originalJson = JsonObject(
                    base.originalJson + ("maps" to JsonArray(listOf(map))),
                ))

                val file = ProjectIndexEditor(PgmMapDecoder())
                    .mergeAndWrite(bundle, bundle.draft, "旧地图").getOrThrow()

                assertEquals(path, file.readFirstMap()["stcmPath"]!!.jsonPrimitive.content)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteMapAndWrite_removesReferencesWhenMapDirectoryWasNeverUploaded() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("delete_index_only_map").toFile()
        try {
            java.io.File(root, "project_index.json").writeText(
                """
                {
                  "projectId":"project_1",
                  "maps":[{"mapId":"map_1","mapName":"一层","floorId":"floor_1","floorName":"一层",
                    "rawGridPath":"map_states/map_1/raw_grid","stcmPath":"map_states/map_1/map_1.stcm"}],
                  "points":[{"pointId":"p1","mapId":"map_1"}],
                  "regions":[{"regionId":"r1","mapId":"map_1"}],
                  "roadNetworks":[{"mapId":"map_1"}]
                }
                """.trimIndent(),
            )

            val result = ProjectIndexEditor(PgmMapDecoder())
                .deleteMapAndWrite(root, "map_1")
                .getOrThrow()
            val updated = json.parseToJsonElement(result.projectIndexFile.readText()).jsonObject

            assertTrue((updated["maps"] as JsonArray).isEmpty())
            assertTrue((updated["points"] as JsonArray).isEmpty())
            assertTrue((updated["regions"] as JsonArray).isEmpty())
            assertTrue((updated["roadNetworks"] as JsonArray).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteMapAndWrite_rejectsEmptyAndMismatchedEmbeddedMapPaths() = runBlocking {
        listOf(
            "",
            "map_states/map_2/map_1.pcd",
            "map_states/map_2/map_1.stcm",
            "../map_1.stcm",
        ).forEach { embeddedMapPath ->
            val root = java.nio.file.Files.createTempDirectory("reject_embedded_map_path").toFile()
            try {
                java.io.File(root, "project_index.json").writeText(
                    """
                    {
                      "projectId":"project_1",
                      "maps":[{"mapId":"map_1","floorId":"floor_1",
                        "rawGridPath":"map_states/map_1/raw_grid","stcmPath":"$embeddedMapPath"}]
                    }
                    """.trimIndent(),
                )

                assertTrue(
                    ProjectIndexEditor(PgmMapDecoder())
                        .deleteMapAndWrite(root, "map_1")
                        .isFailure,
                )
            } finally {
                root.deleteRecursively()
            }
        }
    }

    /**
     * 验证人工重定位点位判定函数 [CreateMapRaster.containsWorldPoint] 的边界行为。
     *
     * 测试用例覆盖：
     * - 范围内（含原点 (0,0)）：应返回 `true`；
     * - 范围外（X/Y 任一轴越界 0.1f）：应返回 `false`；
     * - NaN 输入：应直接返回 `false`，避免「NaN in 0..size」永远为 false 之外的意外比较。
     *
     * 该测试是 [CreateMapStep1UiState.canSaveRelocalization] 正确生效的前置条件。
     */
    @Test
    fun relocalizationAcceptsOnlyFinitePointsInsideRasterBounds() {
        assertTrue(relocalizationRaster.containsWorldPoint(MapWorldPoint(2f, 3f)))
        assertTrue(relocalizationRaster.containsWorldPoint(MapWorldPoint(0f, 0f)))
        assertFalse(relocalizationRaster.containsWorldPoint(MapWorldPoint(-0.1f, 3f)))
        assertFalse(relocalizationRaster.containsWorldPoint(MapWorldPoint(10.1f, 3f)))
        assertFalse(relocalizationRaster.containsWorldPoint(MapWorldPoint(Float.NaN, 3f)))
    }

    /**
     * 验证 [CreateMapStep1UiState.canSaveRelocalization] 在各种「不合法状态」下都被正确禁用。
     *
     * 用例矩阵：
     * - 完整合法状态（编辑态 + 范围内点位 + 合法航向） → `true`；
     * - 缺少点位 → `false`；
     * - 点位越界 → `false`；
     * - 航向 181° 越界 → `false`；
     * - 正在提交 → `false`。
     *
     * 与 UI 的「保存」按钮禁用条件一一对应，确保 ViewModel 不会因为并发状态绕过校验。
     */
    @Test
    fun relocalizationSaveRequiresCompleteValidPose() {
        val valid = CreateMapStep1UiState(
            raster = relocalizationRaster,
            isRelocalizationEditing = true,
            relocalizationPosition = MapWorldPoint(2f, 3f),
            relocalizationHeadingDeg = 90f,
        )

        assertTrue(valid.canSaveRelocalization)
        assertFalse(valid.copy(relocalizationPosition = null).canSaveRelocalization)
        assertFalse(valid.copy(relocalizationPosition = MapWorldPoint(20f, 3f)).canSaveRelocalization)
        assertFalse(valid.copy(relocalizationHeadingDeg = 181f).canSaveRelocalization)
        assertFalse(valid.copy(isRelocalizationSubmitting = true).canSaveRelocalization)
    }

    /**
     * 验证 [initialRelocalizationPose] 仅在「机器人当前位姿确实可用」时才返回预填位姿。
     *
     * 覆盖场景：
     * - 合法位姿（X/Y 在栅格内）+ 航向角 200° → 期望裁剪为 180° 后返回；
     * - 入参为 `null` → 返回 `null`，调用方会回退到栅格中心 + 0°；
     * - 位姿 X 坐标超出栅格 → 返回 `null`，避免使用不可信数据预填；
     * - raster 为 null → 返回 `null`，与未加载地图的场景保持一致。
     */
    @Test
    fun relocalizationPrefillsOnlyValidCurrentRobotPose() {
        val pose = DevicePosePayload(2f, 3f, 200f)

        assertEquals(pose.copy(headingDeg = 180f), initialRelocalizationPose(pose, relocalizationRaster))
        assertNull(initialRelocalizationPose(null, relocalizationRaster))
        assertNull(initialRelocalizationPose(pose.copy(x = 20f), relocalizationRaster))
        assertNull(initialRelocalizationPose(pose, null))
    }

    /**
     * 重定位测试专用栅格：
     * - 像素分辨率 100x100；
     * - `resolution = 0.1f` → 整张栅格覆盖世界坐标 `[-5, 5] × [-5, 5]`；
     * - 原点 `(0, 0)` 处于栅格中心，方便围绕 `MapWorldPoint(2f, 3f)` 这种「内部」点构造测试。
     *
     * 该栅格被 [relocalizationAcceptsOnlyFinitePointsInsideRasterBounds]、
     * [relocalizationSaveRequiresCompleteValidPose] 和 [relocalizationPrefillsOnlyValidCurrentRobotPose]
     * 三个测试共同复用。
     */
    private val relocalizationRaster = CreateMapRaster(
        bytes = byteArrayOf(1),
        width = 100,
        height = 100,
        geo = CreateMapGeo(100, 100, 0.1f, 0.0, 0.0, 0f),
        rawGridWidth = 100,
        rawGridHeight = 100,
        editScaleX = 1f,
        editScaleY = 1f,
    )

    private fun point(
        type: CreateMapPointType,
        elevatorDeviceCode: String = "",
        elevatorPointId: String = "",
    ) =
        CreateMapRecordedPoint(
            id = "${type.mqttType}_1",
            sequence = 1,
            type = type,
            pose = DevicePosePayload(x = 1f, y = 2f, headingDeg = 90f),
            elevatorDeviceCode = elevatorDeviceCode,
            elevatorPointId = elevatorPointId,
        )

    private fun testDraft(points: List<CreateMapRecordedPoint>) = CreateMapDraft(
        raster = CreateMapRaster(
            bytes = byteArrayOf(),
            width = 1,
            height = 1,
            geo = CreateMapGeo(1, 1, 0.05f, 0.0, 0.0, 0f),
        ),
        roadCenterLine = emptyList(),
        roadPolygon = emptyList(),
        recordedPoints = points,
    )

    private fun alignmentBundle(
        root: java.io.File,
        existingAlignment: String?,
    ): ProjectEditingBundle {
        val map = mutableMapOf<String, JsonElement>(
            "mapId" to JsonPrimitive("map_1"),
            "mapName" to JsonPrimitive("旧地图"),
            "floorId" to JsonPrimitive("floor_1"),
            "floorName" to JsonPrimitive("一层"),
            "rawGridPath" to JsonPrimitive("map_states/map_1/raw_grid"),
            "stcmPath" to JsonPrimitive("map_states/map_1/map_1.pcd"),
        )
        if (existingAlignment != null) map["alignmentYawDeg"] = JsonPrimitive(existingAlignment)
        return ProjectEditingBundle(
            workspaceRoot = root,
            originalJson = JsonObject(
                mapOf(
                    "projectId" to JsonPrimitive("project_1"),
                    "maps" to JsonArray(listOf(JsonObject(map))),
                    "points" to JsonArray(emptyList()),
                    "regions" to JsonArray(emptyList()),
                    "roadNetworks" to JsonArray(emptyList()),
                )
            ),
            mapId = "map_1",
            mapName = "旧地图",
            floorId = "floor_1",
            floorName = "一层",
            draft = CreateMapDraft(
                raster = CreateMapRaster(
                    bytes = byteArrayOf(),
                    width = 1,
                    height = 1,
                    geo = CreateMapGeo(1, 1, 0.05f, 0.0, 0.0, 0f),
                ),
                roadCenterLine = emptyList(),
                roadPolygon = emptyList(),
                recordedPoints = emptyList(),
            ),
        )
    }

    private fun mapJson(mapId: String, mapName: String): JsonObject = JsonObject(
        mapOf(
            "mapId" to JsonPrimitive(mapId),
            "mapName" to JsonPrimitive(mapName),
            "floorId" to JsonPrimitive("floor_$mapId"),
            "floorName" to JsonPrimitive(mapName),
            "rawGridPath" to JsonPrimitive("map_states/$mapId/raw_grid"),
            "stcmPath" to JsonPrimitive("map_states/$mapId/$mapId.pcd"),
        ),
    )

    private fun java.io.File.readFirstMap(): JsonObject =
        json.parseToJsonElement(readText()).jsonObject["maps"]!!
            .let { it as JsonArray }.single().jsonObject

    private fun java.io.File.readFirstRoad(): JsonObject =
        json.parseToJsonElement(readText()).jsonObject["roadNetworks"]!!
            .let { it as JsonArray }.single().jsonObject
}
