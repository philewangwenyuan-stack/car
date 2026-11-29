package com.sinelynx.bricktransporter.feature.map.di

import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapMessageGateway
import com.sinelynx.bricktransporter.feature.map.create.data.MqttCreateMapMessageGateway
import com.sinelynx.bricktransporter.feature.map.data.MapHomeMessageGateway
import com.sinelynx.bricktransporter.feature.map.data.MqttMapHomeMessageGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MapMessageModule {
    @Binds
    @Singleton
    abstract fun bindMapHomeMessageGateway(
        implementation: MqttMapHomeMessageGateway,
    ): MapHomeMessageGateway

    @Binds
    @Singleton
    abstract fun bindCreateMapMessageGateway(
        implementation: MqttCreateMapMessageGateway,
    ): CreateMapMessageGateway
}
