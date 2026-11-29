package com.sinelynx.bricktransporter.core.mqtt.di

import com.sinelynx.bricktransporter.core.mqtt.client.MqttProtocol
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object MqttModule {

    @Provides
    @Singleton
    fun provideMqttProtocol(): MqttProtocol = MqttProtocol()
}
