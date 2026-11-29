package com.sinelynx.bricktransporter.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import com.sinelynx.bricktransporter.core.database.entity.FloorEntity
import com.sinelynx.bricktransporter.core.database.entity.MapPointEntity
import com.sinelynx.bricktransporter.core.database.entity.MapRegionEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectFileEntity
import com.sinelynx.bricktransporter.core.database.entity.RoadNetworkEntity
import com.sinelynx.bricktransporter.core.database.entity.UserMapEntity
import kotlinx.coroutines.flow.Flow

/** 提供用户项目维度的地图只读查询。 */
@Dao
interface LocalMapDao {
    /**
     * 观察项目楼层，按索引顺序稳定输出。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     */
    @Query(
        "SELECT * FROM user_floor WHERE userId = :userId AND projectId = :projectId " +
            "ORDER BY sortOrder, floorName"
    )
    fun observeFloors(userId: String, projectId: String): Flow<List<FloorEntity>>

    /**
     * 观察项目地图；mapOrder 越大表示在 project_index 中越新。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     */
    @Query(
        "SELECT * FROM user_map WHERE userId = :userId AND projectId = :projectId " +
            "ORDER BY mapOrder DESC"
    )
    fun observeMaps(userId: String, projectId: String): Flow<List<UserMapEntity>>

    /**
     * 观察指定楼层的全部地图，第一项为索引数组中最后出现的地图。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param floorId 项目树楼层 ID。
     */
    @Query(
        "SELECT * FROM user_map WHERE userId = :userId AND projectId = :projectId " +
            "AND floorId = :floorId ORDER BY mapOrder DESC"
    )
    fun observeMapsByFloor(userId: String, projectId: String, floorId: String): Flow<List<UserMapEntity>>

    /**
     * 查询指定楼层最新地图，供 Monitor 建立 floorId 到 mapId 的映射。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param floorId 项目树楼层 ID。
     */
    @Query(
        "SELECT * FROM user_map WHERE userId = :userId AND projectId = :projectId " +
            "AND floorId = :floorId ORDER BY mapOrder DESC LIMIT 1"
    )
    fun observeLatestMapByFloor(userId: String, projectId: String, floorId: String): Flow<UserMapEntity?>

    @Query(
        "SELECT * FROM user_map WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId LIMIT 1"
    )
    fun observeMap(userId: String, projectId: String, mapId: String): Flow<UserMapEntity?>

    /**
     * 观察指定地图的全部点位。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 项目内地图 ID。
     */
    @Query(
        "SELECT * FROM map_point WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId ORDER BY name"
    )
    fun observePoints(userId: String, projectId: String, mapId: String): Flow<List<MapPointEntity>>

    /**
     * 观察指定类型的启用点位。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 项目内地图 ID。
     * @param type 点位业务类型。
     */
    @Query(
        "SELECT * FROM map_point WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId AND type = :type AND enabled = 1 ORDER BY name"
    )
    fun observeEnabledPointsByType(
        userId: String,
        projectId: String,
        mapId: String,
        type: String,
    ): Flow<List<MapPointEntity>>

    /** 一次性读取目标地图，供编辑工作区初始化。 */
    @Query(
        "SELECT * FROM user_map WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId LIMIT 1"
    )
    suspend fun getMap(userId: String, projectId: String, mapId: String): UserMapEntity?

    /** 一次性读取目标地图全部点位，坐标为米制世界坐标。 */
    @Query(
        "SELECT * FROM map_point WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId ORDER BY name"
    )
    suspend fun getPoints(userId: String, projectId: String, mapId: String): List<MapPointEntity>

    /** 一次性读取目标地图全部区域。 */
    @Query(
        "SELECT * FROM map_region WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId ORDER BY sortOrder"
    )
    suspend fun getRegions(userId: String, projectId: String, mapId: String): List<MapRegionEntity>

    /** 观察目标地图路网，缓存替换后自动推送最新数据。 */
    @Query(
        "SELECT * FROM road_network WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId LIMIT 1"
    )
    fun observeRoadNetwork(userId: String, projectId: String, mapId: String): Flow<RoadNetworkEntity?>

    /** 一次性读取目标地图路网。 */
    @Query(
        "SELECT * FROM road_network WHERE userId = :userId AND projectId = :projectId " +
            "AND mapId = :mapId LIMIT 1"
    )
    suspend fun getRoadNetwork(userId: String, projectId: String, mapId: String): RoadNetworkEntity?

    /** 一次性读取项目正式本地文件清单。 */
    @Query(
        "SELECT * FROM project_file WHERE userId = :userId AND projectId = :projectId " +
            "ORDER BY relativePath"
    )
    suspend fun getProjectFiles(userId: String, projectId: String): List<ProjectFileEntity>

}
