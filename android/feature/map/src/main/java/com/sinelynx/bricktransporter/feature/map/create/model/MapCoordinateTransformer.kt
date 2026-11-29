package com.sinelynx.bricktransporter.feature.map.create.model

import kotlin.math.cos
import kotlin.math.sin

/** 二维像素点；单位由方法名明确为原始栅格、编辑 Bitmap 或屏幕像素。 */
data class MapPixelPoint(val x: Float, val y: Float)

/**
 * 统一建图 Step 2～4 的世界、原始栅格、编辑 Bitmap 与 Canvas 屏幕坐标换算。
 *
 * 原始 PGM 栅格是唯一业务基准。Bitmap 解码比例、Canvas 自适应、用户缩放和平移只影响显示，
 * 不会进入保存到 `project_index.json` 的米制世界坐标。
 *
 * @property raster 包含原始栅格尺寸、编辑尺寸和 YAML 地理元数据的地图。
 */
class MapCoordinateTransformer(
    private val raster: CreateMapRaster,
) {
    init {
        require(raster.rawGridWidth > 0 && raster.rawGridHeight > 0) { "原始栅格尺寸必须大于 0" }
        require(raster.width > 0 && raster.height > 0) { "编辑 Bitmap 尺寸必须大于 0" }
        require(raster.geo.resolution > 0f) { "地图分辨率必须大于 0" }
    }

    /**
     * 将米制世界坐标转换为原始 PGM 左上角原点的栅格坐标。
     *
     * @param world 米制世界坐标。
     */
    fun worldToRawGrid(world: MapWorldPoint): MapPixelPoint {
        val geo = raster.geo
        val dx = world.x - geo.originX.toFloat()
        val dy = world.y - geo.originY.toFloat()
        val radians = Math.toRadians(geo.headingDeg.toDouble())
        val cosine = cos(radians).toFloat()
        val sine = sin(radians).toFloat()
        val localX = cosine * dx + sine * dy
        val localY = -sine * dx + cosine * dy
        return MapPixelPoint(
            x = localX / geo.resolution,
            y = raster.rawGridHeight - localY / geo.resolution,
        )
    }

    /**
     * 将原始 PGM 栅格坐标转换为米制世界坐标。
     *
     * @param rawGrid 原始 PGM 左上角原点的像素坐标。
     */
    fun rawGridToWorld(rawGrid: MapPixelPoint): MapWorldPoint {
        val geo = raster.geo
        val localX = rawGrid.x * geo.resolution
        val localY = (raster.rawGridHeight - rawGrid.y) * geo.resolution
        val radians = Math.toRadians(geo.headingDeg.toDouble())
        val cosine = cos(radians).toFloat()
        val sine = sin(radians).toFloat()
        return MapWorldPoint(
            x = geo.originX.toFloat() + cosine * localX - sine * localY,
            y = geo.originY.toFloat() + sine * localX + cosine * localY,
        )
    }

    /** 将原始栅格像素转换为编辑 Bitmap 像素。 */
    fun rawGridToEdit(rawGrid: MapPixelPoint): MapPixelPoint = MapPixelPoint(
        rawGrid.x * raster.editScaleX,
        rawGrid.y * raster.editScaleY,
    )

    /** 将编辑 Bitmap 像素还原为原始栅格像素。 */
    fun editToRawGrid(edit: MapPixelPoint): MapPixelPoint = MapPixelPoint(
        edit.x / raster.editScaleX,
        edit.y / raster.editScaleY,
    )

    /** 将米制世界坐标直接转换为编辑 Bitmap 像素。 */
    fun worldToEdit(world: MapWorldPoint): MapPixelPoint = rawGridToEdit(worldToRawGrid(world))

    /** 将编辑 Bitmap 像素直接转换为米制世界坐标。 */
    fun editToWorld(edit: MapPixelPoint): MapWorldPoint = rawGridToWorld(editToRawGrid(edit))

    /**
     * 将原始栅格像素转换为 APP 实际解码出的、尚未经过 Canvas 显示缩放的图片像素。
     *
     * [imageWidth]、[imageHeight] 使用 Bitmap 的真实尺寸，避免图片元数据与实际解码尺寸
     * 不一致时将显示比例误带入地图坐标。
     */
    fun rawGridToImage(
        rawGrid: MapPixelPoint,
        imageWidth: Int,
        imageHeight: Int,
    ): MapPixelPoint {
        require(imageWidth > 0 && imageHeight > 0) { "图片尺寸必须大于 0" }
        return MapPixelPoint(
            x = rawGrid.x * imageWidth / raster.rawGridWidth,
            y = rawGrid.y * imageHeight / raster.rawGridHeight,
        )
    }

    /** 将 APP 缩放前图片像素还原为原始地图栅格像素。 */
    fun imageToRawGrid(
        image: MapPixelPoint,
        imageWidth: Int,
        imageHeight: Int,
    ): MapPixelPoint {
        require(imageWidth > 0 && imageHeight > 0) { "图片尺寸必须大于 0" }
        return MapPixelPoint(
            x = image.x * raster.rawGridWidth / imageWidth,
            y = image.y * raster.rawGridHeight / imageHeight,
        )
    }

    /** 将米制地图坐标转换为 APP 缩放前图片像素。 */
    fun worldToImage(
        world: MapWorldPoint,
        imageWidth: Int,
        imageHeight: Int,
    ): MapPixelPoint = rawGridToImage(worldToRawGrid(world), imageWidth, imageHeight)

    /** 将 APP 缩放前图片像素转换为米制地图坐标。 */
    fun imageToWorld(
        image: MapPixelPoint,
        imageWidth: Int,
        imageHeight: Int,
    ): MapWorldPoint = rawGridToWorld(imageToRawGrid(image, imageWidth, imageHeight))

    /**
     * 计算地图在 Canvas 中等比居中的显示变换。
     *
     * @param viewportWidth Canvas 宽度，单位为屏幕像素。
     * @param viewportHeight Canvas 高度，单位为屏幕像素。
     * @param userZoom 用户缩放，叠加在自适应比例之上。
     * @param panX 用户平移 X，单位为屏幕像素。
     * @param panY 用户平移 Y，单位为屏幕像素。
     */
    fun viewportTransform(
        viewportWidth: Float,
        viewportHeight: Float,
        userZoom: Float = 1f,
        panX: Float = 0f,
        panY: Float = 0f,
    ): MapViewportTransform {
        require(viewportWidth > 0f && viewportHeight > 0f) { "Canvas 尺寸必须大于 0" }
        require(userZoom > 0f) { "用户缩放必须大于 0" }
        val fitScale = minOf(viewportWidth / raster.width, viewportHeight / raster.height)
        val shownWidth = raster.width * fitScale
        val shownHeight = raster.height * fitScale
        return MapViewportTransform(
            fitScale = fitScale,
            userZoom = userZoom,
            centerOffsetX = (viewportWidth - shownWidth) / 2f,
            centerOffsetY = (viewportHeight - shownHeight) / 2f,
            panX = panX,
            panY = panY,
        )
    }
}

/**
 * Canvas 显示变换，提供编辑 Bitmap 与屏幕像素的可逆换算。
 *
 * @property fitScale 保持宽高比的自适应比例。
 * @property userZoom 用户缩放比例。
 * @property centerOffsetX 自适应居中留白 X，单位为屏幕像素。
 * @property centerOffsetY 自适应居中留白 Y，单位为屏幕像素。
 * @property panX 用户平移 X，单位为屏幕像素。
 * @property panY 用户平移 Y，单位为屏幕像素。
 */
data class MapViewportTransform(
    val fitScale: Float,
    val userZoom: Float,
    val centerOffsetX: Float,
    val centerOffsetY: Float,
    val panX: Float,
    val panY: Float,
) {
    /** 将编辑 Bitmap 像素映射到屏幕像素。 */
    fun editToScreen(edit: MapPixelPoint): MapPixelPoint {
        val scale = fitScale * userZoom
        return MapPixelPoint(
            centerOffsetX + edit.x * scale + panX,
            centerOffsetY + edit.y * scale + panY,
        )
    }

    /** 将手势屏幕像素按完全相反顺序还原为编辑 Bitmap 像素。 */
    fun screenToEdit(screen: MapPixelPoint): MapPixelPoint {
        val scale = fitScale * userZoom
        return MapPixelPoint(
            (screen.x - centerOffsetX - panX) / scale,
            (screen.y - centerOffsetY - panY) / scale,
        )
    }
}
