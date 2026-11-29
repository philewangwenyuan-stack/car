package com.sinelynx.bricktransporter.core.database.di

import android.content.Context
import androidx.room.Room
import com.sinelynx.bricktransporter.core.database.AppDatabase
import com.sinelynx.bricktransporter.core.database.dao.LocalMapDao
import com.sinelynx.bricktransporter.core.database.dao.TaskDao
import com.sinelynx.bricktransporter.core.database.dao.UserDataSyncDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 数据库及 DAO 依赖。
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /**
     * 提供数据库实例
     *
     * @param context 应用上下文
     * @return 应用数据库实例
     * @author Dreamj
     */
    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context
    ): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            AppDatabase.DATABASE_NAME
        )
            .fallbackToDestructiveMigration(true)
            .build()
    }

    @Provides
    @Singleton
    fun provideLocalMapDao(database: AppDatabase): LocalMapDao = database.localMapDao()

    @Provides
    @Singleton
    fun provideUserDataSyncDao(database: AppDatabase): UserDataSyncDao = database.userDataSyncDao()

    @Provides
    @Singleton
    fun provideTaskDao(database: AppDatabase): TaskDao = database.taskDao()
}
