package com.sinelynx.bricktransporter.core.network.di

import android.content.Context
import com.chuckerteam.chucker.api.ChuckerInterceptor
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.sinelynx.bricktransporter.core.network.BuildConfig
import com.sinelynx.bricktransporter.core.network.interceptor.AuthInterceptor
import com.sinelynx.bricktransporter.core.network.interceptor.HttpTimingInterceptor
import com.sinelynx.bricktransporter.core.network.interceptor.LoggingInterceptor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * 网络模块
 * 负责提供网络相关的依赖注入
 *
 * @author Dreamj
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    // 使用BuildConfig中的BASE_URL替换硬编码值
    private const val BASE_URL = "http://14.18.103.194:19001/"
//    private val BASE_URL = ""

    /**
     * 提供JSON序列化配置
     *
     * @return JSON序列化实例
     * @author Dreamj
     */
    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
//        encodeDefaults = true
    }

    /**
     * 提供OkHttpClient实例
     *
     * @param authInterceptor 认证拦截器
     * @param loggingInterceptor 日志拦截器
     * @param context 应用上下文
     * @return OkHttpClient实例
     * @author Dreamj
     */
    @Provides
    @Singleton
    fun provideOkHttpClient(
        authInterceptor: AuthInterceptor,
        loggingInterceptor: HttpLoggingInterceptor,
        customLoggingInterceptor: LoggingInterceptor,
        httpTimingInterceptor: HttpTimingInterceptor,
        @ApplicationContext context: Context
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS) // 连接超时时间
            .writeTimeout(10, TimeUnit.SECONDS) // 写超时时间
            .readTimeout(10, TimeUnit.SECONDS) // 读超时时间
            .addInterceptor(authInterceptor)
            .addInterceptor(loggingInterceptor)
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(httpTimingInterceptor)
                    addInterceptor(customLoggingInterceptor.init())
                    addInterceptor(
                        ChuckerInterceptor.Builder(context)
                            .redactHeaders("Authorization", "token")
                            .build()
                    )
                }
            }
            // 请求失败重试
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * 提供Retrofit实例
     *
     * @param okHttpClient OkHttp客户端
     * @param json JSON序列化实例
     * @return Retrofit实例
     * @author Dreamj
     */
    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        json: Json
    ): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    /**
     * 提供日志拦截器
     *
     * @return 日志拦截器实例
     * @author Dreamj
     */
    @Provides
    @Singleton
    fun provideLoggingInterceptor(): HttpLoggingInterceptor {
        return HttpLoggingInterceptor().apply {
            redactHeader("Authorization")
            redactHeader("token")
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BODY
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }
    }

    /**
     * 提供文件上传专用的OkHttpClient
     *
     * @param context 应用上下文
     * @return 文件上传专用OkHttpClient实例
     * @author Dreamj
     */
    @Provides
    @Singleton
    @FileUploadQualifier
    fun provideFileUploadOkHttpClient(
        @ApplicationContext context: Context
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(
                        ChuckerInterceptor.Builder(context)
                            .redactHeaders("Authorization", "token")
                            .build()
                    )
                    addInterceptor(HttpLoggingInterceptor().apply {
                        redactHeader("Authorization")
                        redactHeader("token")
                        level = HttpLoggingInterceptor.Level.BODY
                    })
                }
            }
            .build()
    }

    /**
     * 提供项目文件流式下载客户端。
     *
     * 文件地址由文件列表接口直接返回，可能指向独立文件服务器，因此不附加业务 Token，
     * 也不启用 BODY 日志或 Chucker，避免大型 PGM/PCD 文件被完整缓存到调试日志。
     *
     * @return 允许长时间读取并自动跟随重定向的 OkHttpClient。
     */
    @Provides
    @Singleton
    @ProjectFileDownloadQualifier
    fun provideProjectFileDownloadOkHttpClient(
        httpTimingInterceptor: HttpTimingInterceptor,
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .apply {
            if (BuildConfig.DEBUG) addInterceptor(httpTimingInterceptor)
        }
        .build()
}
