package com.sinelynx.bricktransporter.core.data.filedata

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 按项目串行执行“读取最新索引 → 修改 → 发布云端 → 提交本地”的完整操作。
 *
 * 仅给上传步骤加锁是不够的：两个操作若先读到同一份旧索引，后上传者仍会覆盖前者的修改。
 * 因此新建任务、删除任务、日志回写和项目同步都需要在读取基线之前进入同一个项目锁。
 *
 * Hilt 注入的单例让各模块使用同一张锁表；键只有 projectId，不包含 userId，
 * 所以同一项目即使由不同本地用户访问也会互斥，不同项目则可以并行。
 * 该锁仅协调当前进程内使用此实例的调用，不能阻止其他客户端写入，也不是云端事务。
 */
@Singleton
class ProjectIndexMutationLock @Inject constructor() {
    // 锁释放后仍保留实例。若直接移除，已有等待者可能继续等待旧锁，而新调用拿到新锁，
    // 导致同一项目同时进入两个临界区。这里不做锁表回收。
    private val locks = ConcurrentHashMap<String, Mutex>()

    /**
     * 等待指定项目空闲后执行 block，正常结束、抛错或取消时均由 withLock 释放锁。
     * Mutex 不可重入：block 内及其间接调用不得再次申请同一项目的锁，否则会等待自己。
     * 调用方必须把所有依赖同一份索引快照的读写放在 block 内，而不是只包住单次写文件。
     */
    suspend fun <T> withProjectLock(projectId: String, block: suspend () -> T): T {
        val key = projectId.trim().also { require(it.isNotEmpty()) { "项目 ID 不能为空" } }
        return locks.getOrPut(key, ::Mutex).withLock { block() }
    }
}
