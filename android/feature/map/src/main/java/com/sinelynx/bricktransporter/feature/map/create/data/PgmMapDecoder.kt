package com.sinelynx.bricktransporter.feature.map.create.data

import android.graphics.Bitmap
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapGeo
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * 流式解码 ROS P2/P5 PGM，并生成最长边不超过 2048px 的编辑 Bitmap。
 *
 * 解码仅分配目标尺寸的 ARGB 像素数组；大图不会先创建完整原始 ARGB Bitmap。降采样使用最近邻，
 * 保持占用栅格的离散边界。
 */
class PgmMapDecoder @Inject constructor() {
    /**
     * 解析 YAML 引用的 PGM 并生成编辑栅格。
     *
     * 此挂起方法在 IO 线程执行。YAML 图片路径必须位于 [workspaceRoot] 内；文件截断、尺寸非法、
     * 像素不足或格式不支持时返回失败。
     *
     * @param workspaceRoot `TileCarrierProject` 编辑工作区根目录。
     * @param yamlFile 目标地图的 `map.yaml` 文件。
     * @return 包含 PNG 编辑图字节、原始尺寸、实际 X/Y 缩放比例和米制地理元数据的栅格。
     */
    suspend fun decode(workspaceRoot: File, yamlFile: File): Result<CreateMapRaster> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(workspaceRoot.isDirectory) { "地图编辑工作区不存在" }
                require(yamlFile.isFile) { "缺少 map.yaml" }
                val yaml = parseYaml(workspaceRoot, yamlFile)
                RandomAccessFile(yaml.imageFile, "r").use { input ->
                    val header = readHeader(input)
                    val target = calculatePgmEditSize(header.width, header.height)
                    val colors = when (header.magic) {
                        "P5" -> decodeP5(input, header, target.first, target.second)
                        "P2" -> decodeP2(input, header, target.first, target.second)
                        else -> error("不支持的 PGM 格式：${header.magic}")
                    }
                    val bitmap = Bitmap.createBitmap(
                        colors,
                        target.first,
                        target.second,
                        Bitmap.Config.ARGB_8888,
                    )
                    val bytes = try {
                        ByteArrayOutputStream().use { output ->
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "编辑地图编码失败" }
                            output.toByteArray()
                        }
                    } finally {
                        bitmap.recycle()
                    }
                    CreateMapRaster(
                        bytes = bytes,
                        width = target.first,
                        height = target.second,
                        geo = CreateMapGeo(
                            mapWidth = header.width,
                            mapHeight = header.height,
                            resolution = yaml.resolution,
                            originX = yaml.originX,
                            originY = yaml.originY,
                            headingDeg = (yaml.originYawRad * 180.0 / PI).toFloat(),
                        ),
                        rawGridWidth = header.width,
                        rawGridHeight = header.height,
                        editScaleX = target.first.toFloat() / header.width,
                        editScaleY = target.second.toFloat() / header.height,
                        pgmLocalPath = yaml.imageFile.absolutePath,
                        yamlLocalPath = yamlFile.absolutePath,
                    )
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    /** 读取 PGM 头部并将文件指针停在第一个像素字节。 */
    private fun readHeader(input: RandomAccessFile): PgmHeader {
        val magic = input.nextToken() ?: error("PGM 文件为空")
        require(magic == "P2" || magic == "P5") { "PGM magic 必须为 P2 或 P5" }
        val width = input.nextToken()?.toIntOrNull() ?: error("PGM 宽度无效")
        val height = input.nextToken()?.toIntOrNull() ?: error("PGM 高度无效")
        val maxValue = input.nextToken()?.toIntOrNull() ?: error("PGM maxValue 无效")
        require(width in 1..MAX_GRID_EDGE && height in 1..MAX_GRID_EDGE) { "PGM 尺寸超出允许范围" }
        require(maxValue in 1..65_535) { "PGM maxValue 必须位于 1..65535" }
        return PgmHeader(magic, width, height, maxValue, input.filePointer)
    }

    /** 按目标行随机读取 P5 二进制栅格，避免分配原始 ARGB 图。 */
    private fun decodeP5(
        input: RandomAccessFile,
        header: PgmHeader,
        targetWidth: Int,
        targetHeight: Int,
    ): IntArray {
        val bytesPerSample = if (header.maxValue < 256) 1 else 2
        val expectedBytes = header.width.toLong() * header.height * bytesPerSample
        require(input.length() - header.dataOffset >= expectedBytes) { "P5 像素数据截断" }
        val rowBytes = header.width * bytesPerSample
        val row = ByteArray(rowBytes)
        val colors = IntArray(targetWidth * targetHeight)
        repeat(targetHeight) { targetY ->
            val sourceY = nearestSourceIndex(targetY, targetHeight, header.height)
            input.seek(header.dataOffset + sourceY.toLong() * rowBytes)
            input.readFully(row)
            repeat(targetWidth) { targetX ->
                val sourceX = nearestSourceIndex(targetX, targetWidth, header.width)
                val offset = sourceX * bytesPerSample
                val sample = if (bytesPerSample == 1) {
                    row[offset].toInt() and 0xff
                } else {
                    ((row[offset].toInt() and 0xff) shl 8) or (row[offset + 1].toInt() and 0xff)
                }
                colors[targetY * targetWidth + targetX] = sample.toArgb(header.maxValue)
            }
        }
        return colors
    }

    /** 顺序读取 P2 文本栅格，只保留最近邻命中的目标像素。 */
    private fun decodeP2(
        input: RandomAccessFile,
        header: PgmHeader,
        targetWidth: Int,
        targetHeight: Int,
    ): IntArray {
        val sourceXs = IntArray(targetWidth) { nearestSourceIndex(it, targetWidth, header.width) }
        val sourceYs = IntArray(targetHeight) { nearestSourceIndex(it, targetHeight, header.height) }
        val targetBySourceX = sourceXs.withIndex().associate { it.value to it.index }
        val targetBySourceY = sourceYs.withIndex().associate { it.value to it.index }
        val colors = IntArray(targetWidth * targetHeight)
        repeat(header.height) { sourceY ->
            repeat(header.width) { sourceX ->
                val token = input.nextToken() ?: error("P2 像素数据截断")
                val sample = token.toIntOrNull() ?: error("P2 像素值无效")
                require(sample in 0..header.maxValue) { "P2 像素值超出 maxValue" }
                val targetY = targetBySourceY[sourceY]
                val targetX = targetBySourceX[sourceX]
                if (targetY != null && targetX != null) {
                    colors[targetY * targetWidth + targetX] = sample.toArgb(header.maxValue)
                }
            }
        }
        return colors
    }

    private companion object {
        const val MAX_GRID_EDGE = 100_000
    }
}

/**
 * 计算保持宽高比且最长边不超过 2048px 的编辑 Bitmap 尺寸。
 *
 * @param width 原始 PGM 宽度，单位像素。
 * @param height 原始 PGM 高度，单位像素。
 */
internal fun calculatePgmEditSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0) { "PGM 尺寸必须大于 0" }
    val scale = minOf(1f, 2048f / maxOf(width, height))
    return (width * scale).roundToInt().coerceAtLeast(1) to
        (height * scale).roundToInt().coerceAtLeast(1)
}

private data class PgmHeader(
    val magic: String,
    val width: Int,
    val height: Int,
    val maxValue: Int,
    val dataOffset: Long,
)

private data class MapYaml(
    val imageFile: File,
    val resolution: Float,
    val originX: Double,
    val originY: Double,
    val originYawRad: Double,
)

/** 解析本流程需要的 ROS YAML 字段并阻止 image 路径逃逸工作区。 */
private fun parseYaml(workspaceRoot: File, yamlFile: File): MapYaml {
    val lines = yamlFile.readLines(Charsets.UTF_8)
    fun value(key: String): String = lines.firstOrNull { it.substringBefore('#').trimStart().startsWith("$key:") }
        ?.substringAfter(':')?.substringBefore('#')?.trim()?.trim('"', '\'')
        ?: error("map.yaml 缺少 $key")
    val resolution = value("resolution").toFloatOrNull()?.takeIf { it > 0f }
        ?: error("map.yaml resolution 无效")
    val origin = value("origin").removeSurrounding("[", "]").split(',').map(String::trim)
    require(origin.size >= 3) { "map.yaml origin 必须包含 x、y、yaw" }
    val root = workspaceRoot.canonicalFile
    val image = File(yamlFile.parentFile, value("image")).canonicalFile
    require(image.path.startsWith(root.path + File.separator) && image.isFile) { "map.yaml image 路径越界或不存在" }
    return MapYaml(
        imageFile = image,
        resolution = resolution,
        originX = origin[0].toDouble(),
        originY = origin[1].toDouble(),
        originYawRad = origin[2].toDouble(),
    )
}

/** PGM token 读取器，支持任意空白符与 `#` 行注释。 */
private fun RandomAccessFile.nextToken(): String? {
    val token = StringBuilder()
    var inComment = false
    while (filePointer < length()) {
        val value = read()
        if (value < 0) break
        val char = value.toChar()
        if (inComment) {
            if (char == '\n' || char == '\r') inComment = false
            continue
        }
        if (char == '#' && token.isEmpty()) {
            inComment = true
            continue
        }
        if (char.isWhitespace()) {
            if (token.isNotEmpty()) {
                if (char == '\r' && filePointer < length()) {
                    val next = read()
                    if (next != '\n'.code) seek(filePointer - 1)
                }
                return token.toString()
            }
            continue
        }
        token.append(char)
    }
    return token.takeIf { it.isNotEmpty() }?.toString()
}

private fun nearestSourceIndex(target: Int, targetSize: Int, sourceSize: Int): Int =
    (((target + 0.5) * sourceSize / targetSize).toInt()).coerceIn(0, sourceSize - 1)

private fun Int.toArgb(maxValue: Int): Int {
    val gray = (this * 255L / maxValue).toInt().coerceIn(0, 255)
    return (0xff shl 24) or (gray shl 16) or (gray shl 8) or gray
}
