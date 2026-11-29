package com.sinelynx.bricktransporter.core.data.repository

import com.sinelynx.bricktransporter.core.database.dao.TaskDao
import com.sinelynx.bricktransporter.core.database.entity.TaskEntity
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

interface LocalTaskRepository {
    suspend fun saveTask(task: TaskEntity): Result<Unit>
    suspend fun saveTasks(tasks: List<TaskEntity>): Result<Unit>
    fun observeTasks(userId: String, projectId: String): Flow<List<TaskEntity>>
    fun getTasksByTimeRange(
        userId: String,
        projectId: String,
        startMs: Long,
        endMs: Long,
    ): Flow<List<TaskEntity>>
    suspend fun getTaskById(userId: String, projectId: String, taskId: String): TaskEntity?
    suspend fun getUnfinishedTasks(userId: String, projectId: String): List<TaskEntity>
    suspend fun syncValidTasks(userId: String, projectId: String, validTasks: List<TaskEntity>): Result<Unit>
}

@Singleton
class DefaultLocalTaskRepository @Inject constructor(
    private val taskDao: TaskDao,
) : LocalTaskRepository {

    override suspend fun saveTask(task: TaskEntity): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            taskDao.insertOrReplace(task)
        }
    }

    override suspend fun saveTasks(tasks: List<TaskEntity>): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            taskDao.insertOrReplaceAll(tasks)
        }
    }

    override fun observeTasks(userId: String, projectId: String): Flow<List<TaskEntity>> =
        taskDao.observeTasks(userId, projectId)

    override fun getTasksByTimeRange(
        userId: String,
        projectId: String,
        startMs: Long,
        endMs: Long,
    ): Flow<List<TaskEntity>> = taskDao.getTasksByTimeRange(userId, projectId, startMs, endMs)

    override suspend fun getTaskById(userId: String, projectId: String, taskId: String): TaskEntity? =
        withContext(Dispatchers.IO) {
            taskDao.getTaskById(userId, projectId, taskId)
        }

    override suspend fun getUnfinishedTasks(userId: String, projectId: String): List<TaskEntity> =
        withContext(Dispatchers.IO) {
            taskDao.getUnfinishedTasks(userId, projectId)
        }

    override suspend fun syncValidTasks(
        userId: String,
        projectId: String,
        validTasks: List<TaskEntity>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val validTaskIds = validTasks.map { it.taskId }.filter { it.isNotBlank() }
            if (validTaskIds.isEmpty()) {
                taskDao.deleteProjectTasks(userId, projectId)
            } else {
                taskDao.deleteTasksNotIn(userId, projectId, validTaskIds)
                taskDao.insertOrReplaceAll(validTasks)
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TaskRepositoryModule {
    @Binds
    @Singleton
    abstract fun bindLocalTaskRepository(
        impl: DefaultLocalTaskRepository,
    ): LocalTaskRepository
}
