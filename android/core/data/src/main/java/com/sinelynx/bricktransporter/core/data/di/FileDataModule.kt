package com.sinelynx.bricktransporter.core.data.di

import com.sinelynx.bricktransporter.core.data.filedata.FileDataExchange
import com.sinelynx.bricktransporter.core.data.filedata.FileDataExchangeImpl
import com.sinelynx.bricktransporter.core.data.filedata.UserDataSyncCoordinator
import com.sinelynx.bricktransporter.core.data.filedata.UserDataSyncCoordinatorImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** 提供项目文件交换与同步协调器的 Hilt 绑定。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class FileDataModule {
    /** 将项目文件网络与下载实现绑定到领域接口。 */
    @Binds
    @Singleton
    abstract fun bindFileDataExchange(implementation: FileDataExchangeImpl): FileDataExchange

    /** 将项目文件同步实现绑定到应用级协调器接口。 */
    @Binds
    @Singleton
    abstract fun bindUserDataSyncCoordinator(
        implementation: UserDataSyncCoordinatorImpl,
    ): UserDataSyncCoordinator
}
