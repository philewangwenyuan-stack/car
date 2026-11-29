package com.sinelynx.bricktransporter

import android.app.Application
import android.content.res.Configuration
import androidx.compose.material3.TopAppBarState
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.util.storage.MMKVUtils
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlin.and

/**
 * 全局Application
 *
 * @author Dreamj
 */
@HiltAndroidApp
class BrickTransporterApplication : Application() {
    //注入全局状态管理器
    @Inject
    lateinit var appStateManager: AppState

    @Inject
    lateinit var platformMqttClient: PlatformMqttClient

    override fun onCreate() {
        super.onCreate()
        initToast()
        initMMKV()
        appStateManager.initialize()
        platformMqttClient.start()
    }


    /**
     * 初始化 Toast 框架
     *
     * @author Dreamj
     */
    private fun initToast() {
        // 检测当前是否为深色模式
        val isDarkTheme = resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

        // 初始化Toast，传递深色模式参数
        ToastUtils.init(this, isDarkTheme)
    }

    /**
     * 初始化 MMKV 框架
     *
     * @author Dreamj
     */
    private fun initMMKV() {
        MMKVUtils.init(this)
    }

}



