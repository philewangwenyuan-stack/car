package com.sinelynx.bricktransporter.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.sinelynx.bricktransporter.core.database.entity.TaskEntity
import kotlinx.coroutines.flow.Flow

/** 提供用户项目维度的任务记录读写与时间范围检索。 */
@Dao
interface TaskDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(task: TaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplaceAll(tasks: List<TaskEntity>)

    @Query(
        "SELECT * FROM task_record WHERE userId = :userId AND projectId = :projectId " +
            "ORDER BY createdAt DESC"
    )
    fun observeTasks(userId: String, projectId: String): Flow<List<TaskEntity>>

    /**
     * 根据开始和结束时间范围检索任务记录。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param startMs 检索起始毫秒戳（包含）。
     * @param endMs 检索截止毫秒戳（包含）。
     */
    @Query(
        "SELECT * FROM task_record WHERE userId = :userId AND projectId = :projectId " +
            "AND startTime >= :startMs AND startTime <= :endMs " +
            "ORDER BY startTime DESC"
    )
    fun getTasksByTimeRange(
        userId: String,
        projectId: String,
        startMs: Long,
        endMs: Long,
    ): Flow<List<TaskEntity>>

    @Query(
        "SELECT * FROM task_record WHERE userId = :userId AND projectId = :projectId " +
            "AND taskId = :taskId LIMIT 1"
    )
    suspend fun getTaskById(userId: String, projectId: String, taskId: String): TaskEntity?

    @Query(
        "SELECT * FROM task_record WHERE userId = :userId AND projectId = :projectId " +
            "AND startTime > 0 AND (endTime = 0 OR endTime IS NULL)"
    )
    suspend fun getUnfinishedTasks(userId: String, projectId: String): List<TaskEntity>

    @Query("DELETE FROM task_record WHERE userId = :userId AND projectId = :projectId")
    suspend fun deleteProjectTasks(userId: String, projectId: String)

    @Query(
        "DELETE FROM task_record WHERE userId = :userId AND projectId = :projectId " +
            "AND taskId NOT IN (:validTaskIds)"
    )
    suspend fun deleteTasksNotIn(userId: String, projectId: String, validTaskIds: List<String>)
}
