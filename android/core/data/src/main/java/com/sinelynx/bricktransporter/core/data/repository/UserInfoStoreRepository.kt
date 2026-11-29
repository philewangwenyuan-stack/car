package com.sinelynx.bricktransporter.core.data.repository

import com.sinelynx.bricktransporter.core.datastore.datasource.userinfo.UserInfoStoreDataSource
import com.sinelynx.bricktransporter.core.model.entity.User
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用户信息本地存储仓库
 * 负责处理用户个人信息的本地存储操作
 *
 * @param userInfoStoreDataSource 用户信息本地数据源
 * @author Dreamj
 */
@Singleton
class UserInfoStoreRepository @Inject constructor(
    private val userInfoStoreDataSource: UserInfoStoreDataSource
) {
    /**
     * 保存用户信息到本地
     *
     * @param user 用户信息
     * @author Dreamj
     */
    suspend fun saveUserInfo(user: User) {
        userInfoStoreDataSource.saveUserInfo(user)
    }

    /**
     * 从本地获取用户信息
     *
     * @return 用户信息，如不存在则返回null
     * @author Dreamj
     */
    suspend fun getUserInfo(): User? {
        return userInfoStoreDataSource.getUserInfo()
    }

    /**
     * 清除本地用户信息
     *
     * @author Dreamj
     */
    suspend fun clearUserInfo() {
        userInfoStoreDataSource.clearUserInfo()
    }

}
