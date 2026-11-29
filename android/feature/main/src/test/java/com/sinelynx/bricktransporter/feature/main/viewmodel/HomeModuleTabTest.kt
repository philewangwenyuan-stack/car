package com.sinelynx.bricktransporter.feature.main.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeModuleTabTest {

    @Test
    fun tabsExposeCloudAndDeviceMapManagementInExpectedOrder() {
        assertEquals(
            listOf(
                "设备监控",
                "云端地图管理",
                "设备地图管理",
                "任务列表",
                "系统设置",
            ),
            HomeModuleTab.entries.map(HomeModuleTab::label),
        )
    }
}
