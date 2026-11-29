package com.sinelynx.bricktransporter.core.network.di

import javax.inject.Qualifier

/** 标识仅用于流式下载项目地图文件、且不记录响应体的 OkHttpClient。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ProjectFileDownloadQualifier
