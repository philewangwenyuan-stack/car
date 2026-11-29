package com.sinelynx.bricktransporter.navigation.di

import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface NavigatorEntryPoint {
    fun getAppNavigator(): AppNavigator
}
