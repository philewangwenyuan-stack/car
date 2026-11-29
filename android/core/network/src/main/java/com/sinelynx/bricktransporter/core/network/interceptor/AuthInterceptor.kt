package com.sinelynx.bricktransporter.core.network.interceptor

import com.sinelynx.bricktransporter.core.datastore.datasource.auth.AuthStoreDataSource
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 认证拦截器 - 添加授权头信息
 *
 * @param authStoreDataSource 认证数据存储源
 * @author Dreamj
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val authStoreDataSource: AuthStoreDataSource
) : Interceptor {

    /**
     * 拦截请求并添加认证信息
     *
     * @param chain 拦截器链
     * @return 响应结果
     * @author Dreamj
     */
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()

        // 从 DataStore 获取 token，使用 runBlocking 调用挂起函数
        val token = runBlocking {
            authStoreDataSource.getToken() ?: ""
        }

        // 接口已显式提供 Authorization 时不覆盖调用方指定的认证信息。
        val hasExplicitAuthorization = originalRequest.header("Authorization") != null
        val request = if (token.isNotBlank() && !hasExplicitAuthorization) {
            val bearer = if (token.startsWith("Bearer ")) token else "Bearer $token"
            originalRequest.newBuilder()
                .header("Authorization", bearer)
                .build()
        } else {
            originalRequest
        }

        return chain.proceed(request)
    }
}
