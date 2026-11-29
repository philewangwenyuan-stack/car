package com.sinelynx.bricktransporter.feature.monitor.di

import com.sinelynx.bricktransporter.feature.monitor.data.MonitorMessageGateway
import com.sinelynx.bricktransporter.feature.monitor.data.MqttMonitorMessageGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MonitorMessageModule {

    @Binds
    @Singleton
    abstract fun bindMonitorMessageGateway(
        implementation: MqttMonitorMessageGateway,
    ): MonitorMessageGateway
}
