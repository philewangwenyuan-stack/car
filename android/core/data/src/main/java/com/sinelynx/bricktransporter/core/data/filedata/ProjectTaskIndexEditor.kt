package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.local.AndroidTaskIndexDefinition
import com.sinelynx.bricktransporter.core.model.local.AndroidTaskItemDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 将任务配置写回 project_index.json 和 Android/task_index.json，并原子替换工作区文件。
 */
@Singleton
class ProjectTaskIndexEditor @Inject constructor() {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * 将嵌入式任务配置写回 project_index.json 的 `tasks` 节点，并原子替换工作区项目索引。
     *
     * @param workspaceRoot 编辑工作区根目录。
     * @param taskDefinition 拟保存的嵌入式任务数据对象。
     * @return 成功时返回已更新的 `project_index.json` 文件。
     */
    suspend fun mergeTaskAndWrite(
        workspaceRoot: File,
        taskDefinition: ProjectTaskDefinition,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(workspaceRoot.isDirectory) { "工作区目录不存在" }
            val indexFile = File(workspaceRoot, PROJECT_INDEX_FILE)
            require(indexFile.isFile) { "工作区缺少 $PROJECT_INDEX_FILE" }

            val root = json.parseToJsonElement(indexFile.readText(Charsets.UTF_8)).jsonObject
            val currentTasks = root.array(TASKS).mapNotNull { it as? JsonObject }.toMutableList()

            val newTaskJson = json.encodeToJsonElement(ProjectTaskDefinition.serializer(), taskDefinition).jsonObject
            val existingIndex = currentTasks.indexOfFirst { it.string(TASK_ID) == taskDefinition.taskId }
            if (existingIndex >= 0) {
                currentTasks[existingIndex] = newTaskJson
            } else {
                currentTasks.add(newTaskJson)
            }

            val merged = JsonObject(root + mapOf(
                UPDATED_AT to numericString(System.currentTimeMillis()),
                TASKS to JsonArray(currentTasks),
            ))

            val temp = File(workspaceRoot, ".$PROJECT_INDEX_FILE.task.tmp")
            try {
                temp.writeText(json.encodeToString(JsonObject.serializer(), merged), Charsets.UTF_8)
                json.parseToJsonElement(temp.readText(Charsets.UTF_8)).jsonObject
                Files.move(temp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
            indexFile
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 将 Android 专用的任务元数据写入/更新至 `Android/task_index.json`。
     *
     * @param workspaceRoot 编辑工作区根目录。
     * @param projectId 当前真实项目 ID，不得从任务 ID 推导。
     * @param androidTaskItem 拟保存的 Android 任务条目。
     * @return 成功时返回已更新的 `Android/task_index.json` 文件。
     */
    suspend fun mergeAndroidTaskAndWrite(
        workspaceRoot: File,
        projectId: String,
        androidTaskItem: AndroidTaskItemDefinition,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(workspaceRoot.isDirectory) { "工作区目录不存在" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            val androidFolder = File(workspaceRoot, ANDROID_DIR)
            if (!androidFolder.exists()) {
                check(androidFolder.mkdirs()) { "无法在工作区创建 $ANDROID_DIR 目录" }
            }
            val indexFile = File(androidFolder, TASK_INDEX_FILE)
            val existingIndexDef = indexFile.takeIf(File::isFile)?.let {
                json.decodeFromString(
                    AndroidTaskIndexDefinition.serializer(),
                    it.readText(Charsets.UTF_8),
                )
            }
            require(existingIndexDef?.projectId.isNullOrBlank() || existingIndexDef?.projectId == projectId) {
                "Android 任务索引属于其他项目：${existingIndexDef?.projectId}"
            }

            val currentTasks = existingIndexDef?.tasks?.toMutableList() ?: mutableListOf()
            val existingIndex = currentTasks.indexOfFirst { it.taskId == androidTaskItem.taskId }
            if (existingIndex >= 0) {
                currentTasks[existingIndex] = androidTaskItem
            } else {
                currentTasks.add(androidTaskItem)
            }

            val updatedDef = AndroidTaskIndexDefinition(
                projectId = projectId,
                updatedAt = System.currentTimeMillis(),
                tasks = currentTasks,
            )

            val tempFile = File(androidFolder, ".$TASK_INDEX_FILE.tmp")
            try {
                tempFile.writeText(json.encodeToString(AndroidTaskIndexDefinition.serializer(), updatedDef), Charsets.UTF_8)
                json.decodeFromString(AndroidTaskIndexDefinition.serializer(), tempFile.readText(Charsets.UTF_8))
                Files.move(tempFile.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tempFile.delete()
            }
            indexFile
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 在独立工作区中批量删除两个索引的任务条目，不访问云端，也不修改 Room。
     *
     * 直接操作 JSON 树，只替换 tasks 数组和 updatedAt，不把整个索引反序列化成固定模型，
     * 避免丢失地图、点位、其他任务中的扩展字段。保留的是字段和值，重新序列化仍可能改变排版。
     * 使用完整 taskId 精确匹配，不使用界面省略后的文字，不做前缀匹配。
     * 不存在的 ID 不报错，因此重复删除在任务集合上幂等；updatedAt 仍会刷新。
     *
     * 两个索引先全部解析校验，再开始落盘。这里只保证校验失败时不写入，
     * 不保证两个文件一起原子替换；中途写入失败时应丢弃工作区，不能继续发布其中一个文件。
     */
    suspend fun deleteTasksAndWrite(
        workspaceRoot: File,
        projectId: String,
        taskIds: Set<String>,
    ): Result<TaskIndexFiles> = withContext(Dispatchers.IO) {
        runCatching {
            require(projectId.isNotBlank() && taskIds.isNotEmpty() && taskIds.all(String::isNotBlank))
            val projectFile = File(workspaceRoot, PROJECT_INDEX_FILE)
            val androidFile = File(workspaceRoot, "$ANDROID_DIR/$TASK_INDEX_FILE")
            // project_index 必须存在且属于目标项目；Android 索引允许原本不存在。
            // 缺失时构造同项目的空索引，后续会发布它，不从 Room 或旧缓存补回可能已删除的任务。
            val projectRoot = readTaskIndex(projectFile, projectId)
            val androidRoot = if (androidFile.exists()) readTaskIndex(androidFile, projectId) else
                JsonObject(mapOf("projectId" to JsonPrimitive(projectId), TASKS to JsonArray(emptyList())))
            // root + mapOf 只覆盖这两个顶层字段；filterNot 保留未命中条目的原 JSON 对象和顺序。
            // 某个 taskId 即使出现多次也会全部移除，两份索引各自保留其余内容。
            fun remove(root: JsonObject): JsonObject = JsonObject(root + mapOf(
                UPDATED_AT to numericString(System.currentTimeMillis()),
                TASKS to JsonArray(root.array(TASKS).filterNot { it.jsonObject.string(TASK_ID) in taskIds }),
            ))
            val projectResult = remove(projectRoot)
            val androidResult = remove(androidRoot)
            // 这是工作区内的写入顺序，不是云端发布顺序；发布仍由协调器先 Android 后 project。
            writeIndex(projectFile, projectResult)
            writeIndex(androidFile, androidResult)
            TaskIndexFiles(projectFile, androidFile)
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 返回允许日志回写的任务 ID：必须同时存在于两份最新索引中。
     *
     * 删除先发布 Android 索引，再发布 project_index；中途失败时，Room 和 project_index
     * 可能仍含有已从 Android 索引移除的任务。取交集可以阻止延迟返回的设备日志把它补回去。
     * Android 索引缺失时保守返回空集合；索引损坏或项目不匹配时抛错，不猜测可写任务。
     * 调用方需在项目锁内刷新工作区并持续持锁到写回结束，否则这次判断可能随即过期。
     */
    suspend fun existingTaskIds(workspaceRoot: File, projectId: String): Set<String> =
        withContext(Dispatchers.IO) {
            val project = readTaskIndex(File(workspaceRoot, PROJECT_INDEX_FILE), projectId)
            val androidFile = File(workspaceRoot, "$ANDROID_DIR/$TASK_INDEX_FILE")
            if (!androidFile.isFile) return@withContext emptySet()
            val android = readTaskIndex(androidFile, projectId)
            project.array(TASKS).map { it.jsonObject.string(TASK_ID) }.toSet()
                .intersect(android.array(TASKS).map { it.jsonObject.string(TASK_ID) }.toSet())
        }

    /**
     * 删除和日志回写共用的结构校验，不把格式错误静默当作空任务列表处理。
     * 顶层必须是对象且 projectId 完全一致；tasks 可以缺省，但存在时必须是数组，
     * 数组中的每一项都必须是对象并含有非空 taskId。任一条目不合法就停止整次操作。
     */
    private fun readTaskIndex(file: File, projectId: String): JsonObject {
        val root = json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
        require(root.string("projectId") == projectId) { "${file.name} 属于其他项目或缺少项目 ID" }
        require(root[TASKS] == null || root[TASKS] is JsonArray) { "${file.name} tasks 格式错误" }
        root.array(TASKS).forEach {
            require(it is JsonObject && it.string(TASK_ID).isNotBlank()) { "${file.name} 任务条目格式错误" }
        }
        return root
    }

    /**
     * 先把完整 JSON 写入同目录临时文件，再替换目标，避免序列化中途直接截断原索引。
     * REPLACE_EXISTING 仅表示允许覆盖目标，未声明 ATOMIC_MOVE，不能据此承诺文件系统原子性，
     * 更不构成两个索引之间的事务。finally 仅清理临时文件，不恢复之前写入的另一个索引。
     */
    private fun writeIndex(file: File, root: JsonObject) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "无法创建索引目录" }
        val temp = File(file.parentFile, ".${file.name}.delete.tmp")
        try {
            temp.writeText(json.encodeToString(JsonObject.serializer(), root), Charsets.UTF_8)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private companion object {
        const val PROJECT_INDEX_FILE = "project_index.json"
        const val ANDROID_DIR = "Android"
        const val TASK_INDEX_FILE = "task_index.json"
        const val TASKS = "tasks"
        const val TASK_ID = "taskId"
        const val UPDATED_AT = "updatedAt"
    }
}

/** 两份已编辑的工作区文件，由协调器按规定顺序发布；返回它们不表示云端或 Room 已更新。 */
data class TaskIndexFiles(val projectIndex: File, val androidTaskIndex: File)

private fun JsonObject.array(key: String): JsonArray = get(key) as? JsonArray ?: JsonArray(emptyList())
private fun JsonObject.string(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun numericString(value: Number): JsonPrimitive = JsonPrimitive(value.toString())
