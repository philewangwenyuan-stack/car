package com.sinelynx.bricktransporter.feature.map.viewmodel

/**
 * 实时/显示地图的几何信息载体（尺寸、分辨率、原点及旋转角）。
 */
data class MapGeo(
    val mapWidth: Int = 0,
    val mapHeight: Int = 0,
    val resolution: Float = 0f,
    val originX: Double = 0.0,
    val originY: Double = 0.0,
    val headingDeg: Float = 0f,
    val mapVersion: Int = 0,
)
