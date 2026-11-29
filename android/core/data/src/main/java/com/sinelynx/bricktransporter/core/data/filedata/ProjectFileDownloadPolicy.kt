package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode

/** APP 项目快照不下载嵌入式专用地图文件，并忽略服务器遗留的 STCM 文件。 */
internal fun shouldDownloadProjectFile(relativePath: String): Boolean =
    !isEmbeddedMapFile(relativePath)

internal fun isEmbeddedMapFile(path: String): Boolean =
    path.endsWith(".pcd", ignoreCase = true) || path.endsWith(".stcm", ignoreCase = true)

/** 新建地图增量工作区需要强制刷新的远端文件。 */
internal fun shouldRefreshCreateMapFile(relativePath: String, mapId: String): Boolean =
    relativePath.equals("project_index.json", ignoreCase = true) ||
        relativePath.startsWith("map_states/$mapId/", ignoreCase = true)

private val mapAssetNames = setOf("map.pgm", "map.yaml", "map_metadata.json",
    "preview_raw.jpg", "preview_overlay.jpg", "preview_thumbnail.jpg")

internal fun localMapAssetPath(path: String): String {
    val segments = path.split("/")
    if (segments.size < 3 || segments.first() != "map_states") return path
    val name = segments.last().removePrefix(segments[1] + "_")
    return if (name in mapAssetNames) path.substringBeforeLast("/") + "/" + name else path
}

internal fun restoreMapImageReference(path: String, target: java.io.File) {
    if (!path.startsWith("map_states/") || target.name != "map.yaml") return
    val id = path.split("/")[1]
    val yaml = target.readText()
    val restored = yaml.replace("image: ${id}_map.pgm", "image: map.pgm")
    if (yaml != restored) target.writeText(restored)
}

internal const val ANDROID_TASK_FOLDER = "Android"
internal const val ANDROID_TASK_INDEX_PATH = "Android/task_index.json"

internal fun androidTaskFallbackFolder(rootId: String): String = "Android-$rootId"

internal val ProjectFileTreeNode.folderId: String?
    get() = id.trim().ifEmpty { key.trim() }.takeIf(String::isNotEmpty)

internal fun List<ProjectFileTreeNode>.androidTaskDirectory(rootId: String): ProjectFileTreeNode? {
    for (name in listOf(androidTaskFallbackFolder(rootId), ANDROID_TASK_FOLDER)) {
        val matches = filter {
            it.isDirectoryNode && it.name.equals(name, ignoreCase = true) && it.folderId != null
        }.distinctBy { it.folderId }
        check(matches.size <= 1) { "项目下存在多个 $name 目录" }
        matches.singleOrNull()?.let { return it }
    }
    return null
}

internal const val TASK_INDEX_FILE = "task_index.json"

internal fun List<ProjectFileTreeNode>.hasRootTaskIndex(): Boolean =
    any { it.isFileNode && it.name.equals(TASK_INDEX_FILE, ignoreCase = true) }

internal fun List<ProjectFileTreeNode>.taskIndexFolderId(rootId: String): String? =
    if (hasRootTaskIndex()) rootId else androidTaskDirectory(rootId)?.folderId

/** Normalize the active root-level Android index; other project assets retain their paths. */
internal fun ProjectFileTreeNode.localTaskIndexPath(path: String): String? {
    if (path.equals(TASK_INDEX_FILE, ignoreCase = true)) return ANDROID_TASK_INDEX_PATH
    val segments = path.split("/")
    if (segments.size != 2 || !segments[1].equals("task_index.json", ignoreCase = true)) return path
    val rootId = folderId ?: return path
    if (!segments[0].equals(ANDROID_TASK_FOLDER, true) &&
        !segments[0].equals(androidTaskFallbackFolder(rootId), true)) return path
    if (children.orEmpty().hasRootTaskIndex()) return null
    val active = children.orEmpty().androidTaskDirectory(rootId) ?: return path
    return if (segments[0].equals(active.name, true)) ANDROID_TASK_INDEX_PATH else null
}
