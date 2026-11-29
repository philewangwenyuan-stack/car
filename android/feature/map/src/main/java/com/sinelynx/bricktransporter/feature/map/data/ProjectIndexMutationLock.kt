package com.sinelynx.bricktransporter.feature.map.data

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 保留地图模块原有的类名与调用入口，实际互斥交给 core:data 的项目锁。
 *
 * 通过 Hilt 构造时，delegate 与任务删除、新建任务、日志回写和项目同步注入的是同一单例，
 * 地图模块不会另建锁表。这样旧地图调用点无需迁移包名，也能参与跨模块的项目互斥。
 */
@Singleton
class ProjectIndexMutationLock @Inject constructor(
    private val delegate: com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexMutationLock,
) {
    // 仅为兼容原有手动构造的调用保留无参入口；它会创建独立锁表，并不与 Hilt 单例共享。
    // 需要跨模块互斥的业务代码应使用注入实例，不能自行调用无参构造。
    constructor() : this(com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexMutationLock())

    suspend fun <T> withProjectLock(projectId: String, block: suspend () -> T): T =
        delegate.withProjectLock(projectId, block)
}
