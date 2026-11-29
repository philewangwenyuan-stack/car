package com.sinelynx.bricktransporter.core.datastore.di

import com.sinelynx.bricktransporter.core.datastore.datasource.auth.AuthStoreDataSource
import com.sinelynx.bricktransporter.core.datastore.datasource.auth.AuthStoreDataSourceImpl
import com.sinelynx.bricktransporter.core.datastore.datasource.userinfo.UserInfoStoreDataSource
import com.sinelynx.bricktransporter.core.datastore.datasource.userinfo.UserInfoStoreDataSourceImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 数据存储模块
 * 提供用户认证和用户信息相关的数据源依赖
 *
 * @author Dreamj
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class DataStoreModule {

    /**
     * 提供认证数据源接口实现
     *
     * @param impl 认证数据源实现类
     * @return 认证数据源接口
     * @author Dreamj
     */
    @Binds
    @Singleton
    abstract fun bindAuthStoreDataSource(
        impl: AuthStoreDataSourceImpl
    ): AuthStoreDataSource

    /**
     * 提供用户信息数据源接口实现
     *
     * @param impl 用户信息数据源实现类
     * @return 用户信息数据源接口
     * @author Dreamj
     */
    @Binds
    @Singleton
    abstract fun bindUserInfoStoreDataSource(
        impl: UserInfoStoreDataSourceImpl
    ): UserInfoStoreDataSource
}