package com.sinelynx.bricktransporter.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 用户在文件服务器上的两个聚合文件入口。 */
@Entity(tableName = "user_file_index")
data class UserFileIndexEntity(
    @PrimaryKey
    val userId: String,
    val mapCatalogFileId: String? = null,
    val taskFileId: String? = null,
    val mapSyncedAt: Long? = null,
    val taskSyncedAt: Long? = null,
)
