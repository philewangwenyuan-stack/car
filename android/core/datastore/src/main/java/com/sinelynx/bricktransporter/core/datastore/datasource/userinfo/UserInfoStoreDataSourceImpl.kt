package com.sinelynx.bricktransporter.core.datastore.datasource.userinfo

import com.sinelynx.bricktransporter.core.model.entity.User
import com.sinelynx.bricktransporter.core.util.storage.MMKVUtils
import jakarta.inject.Inject
import kotlinx.serialization.json.Json

/**
 * 本地用户信息相关数据源实现类
 * 负责处理所有与用户信息相关的本地存储
 *
 * @author Dreamj
 */
class UserInfoStoreDataSourceImpl @Inject constructor() : UserInfoStoreDataSource {

    companion object {
        private const val KEY_USER_INFO = "user_info"
    }

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 保存用户信息
     *
     * @param user 用户信息对象
     * @author Dreamj
     */
    override suspend fun saveUserInfo(user: User) {
        val userJson = json.encodeToString(user)
        MMKVUtils.putString(KEY_USER_INFO, userJson)
    }

    /**
     * 获取用户信息
     *
     * @return 用户信息对象，如不存在则返回null
     * @author Dreamj
     */
    override suspend fun getUserInfo(): User? {
        val userJson = MMKVUtils.getString(KEY_USER_INFO, "")
        if (userJson.isEmpty()) return null

        return try {
            json.decodeFromString<User>(userJson)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 清除用户信息
     *
     * @author Dreamj
     */
    override suspend fun clearUserInfo() {
        MMKVUtils.remove(KEY_USER_INFO)
    }

}
