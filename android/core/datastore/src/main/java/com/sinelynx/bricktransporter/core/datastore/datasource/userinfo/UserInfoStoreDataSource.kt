package com.sinelynx.bricktransporter.core.datastore.datasource.userinfo

import com.sinelynx.bricktransporter.core.model.entity.User


/**
 * 本地用户信息相关数据源接口
 *
 * @author Dreamj
 */
interface UserInfoStoreDataSource {

    /**
     * 保存用户信息
     *
     * @param user 用户信息对象
     * @author Dreamj
     */
    suspend fun saveUserInfo(user: User)

    /**
     * 获取用户信息
     *
     * @return 用户信息对象，如不存在则返回null
     * @author Dreamj
     */
    suspend fun getUserInfo(): User?

    /**
     * 清除用户信息
     *
     * @author Dreamj
     */
    suspend fun clearUserInfo()

}
