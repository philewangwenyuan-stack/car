package com.sinelynx.bricktransporter.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.sinelynx.bricktransporter.core.database.dao.LocalMapDao
import com.sinelynx.bricktransporter.core.database.dao.TaskDao
import com.sinelynx.bricktransporter.core.database.dao.UserDataSyncDao
import com.sinelynx.bricktransporter.core.database.entity.FloorEntity
import com.sinelynx.bricktransporter.core.database.entity.MapPointEntity
import com.sinelynx.bricktransporter.core.database.entity.MapRegionEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectFileEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectMapSyncEntity
import com.sinelynx.bricktransporter.core.database.entity.RoadNetworkEntity
import com.sinelynx.bricktransporter.core.database.entity.TaskEntity
import com.sinelynx.bricktransporter.core.database.entity.UserFileIndexEntity
import com.sinelynx.bricktransporter.core.database.entity.UserMapEntity

/**
 * 用户维度的文件数据本地映射。
 *
 * 文件服务器是权威数据源，页面只观察本数据库中的缓存数据。
 */
@Database(
    entities = [
        UserFileIndexEntity::class,
        FloorEntity::class,
        UserMapEntity::class,
        MapPointEntity::class,
        MapRegionEntity::class,
        RoadNetworkEntity::class,
        ProjectFileEntity::class,
        ProjectMapSyncEntity::class,
        TaskEntity::class,
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun localMapDao(): LocalMapDao

    abstract fun userDataSyncDao(): UserDataSyncDao

    abstract fun taskDao(): TaskDao

    companion object {
        // 使用新名称，避免旧项目同为 version 1 的数据库触发 Room schema 校验失败。
        const val DATABASE_NAME = "transportation-robot-database"
    }
}
