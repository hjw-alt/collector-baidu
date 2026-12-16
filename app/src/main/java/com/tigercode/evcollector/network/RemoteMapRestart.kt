package com.tigercode.evcollector.network

import android.content.Context
import com.tigercode.evcollector.AppPreferences
import com.tigercode.evcollector.accessibility.ChargingAccessibilityService
import com.tigercode.evcollector.privileged.ShizukuMapController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only the current durable command may close or reopen its paired map. */
internal object RemoteMapRestart {
    suspend fun prepare(context: Context, allowed: suspend () -> Boolean) {
        close(context, allowed)
        open(context, allowed)
    }

    suspend fun close(context: Context, allowed: suspend () -> Boolean) {
        check(ChargingAccessibilityService.isConnected()) { "无障碍未连接，请在手机上开启采集助手" }
        check(allowed()) { "地图操作已取消" }
        check(TaskLeaseReleaseClient.releasePending(context, "REMOTE_RESTART", "监控台重新启动，归还当前任务")) { "当前任务释放未确认，请检查网络后重试" }
        check(allowed()) { "地图操作已取消" }
        AppPreferences.setRemoteStatus(context, "地图控制：正在通过 Shizuku 关闭地图")
        val result = ShizukuMapController.forceStopMap(context) { AppPreferences.isScanning(context) }
        check(result.success) { result.message }
        AppPreferences.appendLog(context, "地图控制：Shizuku 已关闭地图并核验无残留进程")
        check(allowed()) { "地图操作已取消" }
    }

    suspend fun open(context: Context, allowed: suspend () -> Boolean) {
        check(allowed()) { "地图操作已取消" }
        val service = checkNotNull(ChargingAccessibilityService.current()) { "无障碍服务已断开" }
        AppPreferences.setRemoteStatus(context, "地图控制：正在打开地图")
        // A cold start can outlast the regular launcher's 1.2s recents fallback.
        // Shizuku requests the paired launcher once; wait asynchronously for its real window.
        val opened = ShizukuMapController.launchMapForRemoteRestart(context) {
            !AppPreferences.isScanning(context) && ChargingAccessibilityService.isConnected()
        }
        check(opened.success) { opened.message }
        check(withTimeoutOrNull(15_000L) {
            while (!withContext(Dispatchers.IO) { service.hasAmapWindow() }) {
                check(allowed()) { "地图操作已取消" }
                delay(250L)
            }
            true
        } == true) { "地图未进入前台，请检查锁屏及后台启动权限" }
        check(allowed()) { "地图操作已取消" }
        AppPreferences.appendLog(context, "地图控制：地图已进入前台，准备启动采集")
    }
}
