package com.sinelynx.bricktransporter.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.sinelynx.bricktransporter.core.database.entity.FloorEntity
import com.sinelynx.bricktransporter.core.database.entity.MapPointEntity
import com.sinelynx.bricktransporter.core.database.entity.MapRegionEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectFileEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectMapSyncEntity
import com.sinelynx.bricktransporter.core.database.entity.RoadNetworkEntity
import com.sinelynx.bricktransporter.core.database.entity.UserFileIndexEntity
import com.sinelynx.bricktransporter.core.database.entity.UserMapEntity

/** 同步写入专用 DAO，确保页面不会观察到半套项目文件数据。 */
@Dao
abstract class UserDataSyncDao {
    @Query("SELECT * FROM user_file_index WHERE userId = :userId LIMIT 1")
    abstract suspend fun getFileIndex(userId: String): UserFileIndexEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsertFileIndex(index: UserFileIndexEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertFloors(values: List<FloorEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertMaps(values: List<UserMapEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertPoints(values: List<MapPointEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertRegions(values: List<MapRegionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertRoadNetworks(values: List<RoadNetworkEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertProjectFiles(values: List<ProjectFileEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsertProjectSync(value: ProjectMapSyncEntity)

    @Query("DELETE FROM map_point WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deletePoints(userId: String, projectId: String)

    @Query("DELETE FROM map_region WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteRegions(userId: String, projectId: String)

    @Query("DELETE FROM road_network WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteRoadNetworks(userId: String, projectId: String)

    @Query("DELETE FROM project_file WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteProjectFiles(userId: String, projectId: String)

    @Query("DELETE FROM user_map WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteMaps(userId: String, projectId: String)

    @Query("DELETE FROM user_floor WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteFloors(userId: String, projectId: String)

    @Query("DELETE FROM project_map_sync WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteProjectSync(userId: String, projectId: String)

    @Query("DELETE FROM task_record WHERE userId = :userId AND projectId = :projectId")
    protected abstract suspend fun deleteProjectTasks(userId: String, projectId: String)

    /** 清除指定用户、指定项目的完整地图与任务缓存。 */
    @Transaction
    open suspend fun clearProject(userId: String, projectId: String) {
        deletePoints(userId, projectId)
        deleteRegions(userId, projectId)
        deleteRoadNetworks(userId, projectId)
        deleteProjectFiles(userId, projectId)
        deleteMaps(userId, projectId)
        deleteFloors(userId, projectId)
        deleteProjectSync(userId, projectId)
        deleteProjectTasks(userId, projectId)
    }

    /**
     * 在单个事务中以权威项目快照替换旧缓存。
     *
     * @param sync 本次成功解析的项目版本。
     * @param floors 项目楼层集合。
     * @param maps 项目地图集合。
     * @param points 项目点位集合。
     * @param regions 项目区域集合。
     * @param roadNetworks 项目路网集合。
     * @param files 项目根目录文件清单。
     */
    @Transaction
    open suspend fun replaceProjectMapCache(
        sync: ProjectMapSyncEntity,
        floors: List<FloorEntity>,
        maps: List<UserMapEntity>,
        points: List<MapPointEntity>,
        regions: List<MapRegionEntity>,
        roadNetworks: List<RoadNetworkEntity>,
        files: List<ProjectFileEntity>,
    ) {
        val userId = sync.userId
        val projectId = sync.projectId
        deletePoints(userId, projectId)
        deleteRegions(userId, projectId)
        deleteRoadNetworks(userId, projectId)
        deleteProjectFiles(userId, projectId)
        deleteMaps(userId, projectId)
        deleteFloors(userId, projectId)
        deleteProjectSync(userId, projectId)
        insertFloors(floors)
        insertMaps(maps)
        insertPoints(points)
        insertRegions(regions)
        insertRoadNetworks(roadNetworks)
        insertProjectFiles(files)
        upsertProjectSync(sync)
    }

    @Query("DELETE FROM user_file_index WHERE userId = :userId")
    protected abstract suspend fun deleteFileIndex(userId: String)

    @Query("DELETE FROM map_point WHERE userId = :userId")
    protected abstract suspend fun deleteAllPoints(userId: String)

    @Query("DELETE FROM map_region WHERE userId = :userId")
    protected abstract suspend fun deleteAllRegions(userId: String)

    @Query("DELETE FROM road_network WHERE userId = :userId")
    protected abstract suspend fun deleteAllRoadNetworks(userId: String)

    @Query("DELETE FROM project_file WHERE userId = :userId")
    protected abstract suspend fun deleteAllProjectFiles(userId: String)

    @Query("DELETE FROM project_map_sync WHERE userId = :userId")
    protected abstract suspend fun deleteAllProjectSync(userId: String)

    @Query("DELETE FROM user_map WHERE userId = :userId")
    protected abstract suspend fun deleteAllMaps(userId: String)

    @Query("DELETE FROM user_floor WHERE userId = :userId")
    protected abstract suspend fun deleteAllFloors(userId: String)

    /** 清除指定用户全部项目与任务缓存。 */
    @Transaction
    open suspend fun clearUser(userId: String) {
        deleteAllPoints(userId)
        deleteAllRegions(userId)
        deleteAllRoadNetworks(userId)
        deleteAllProjectFiles(userId)
        deleteAllMaps(userId)
        deleteAllFloors(userId)
        deleteAllProjectSync(userId)
        deleteFileIndex(userId)
    }
}
