package com.tigercode.evcollector.network

import android.content.Context
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import retrofit2.HttpException
import android.os.Build
import android.os.SystemClock
import com.tigercode.evcollector.core.engine.BaiduRestPhase
import com.tigercode.evcollector.core.engine.BaiduWorkRestPolicy
import com.tigercode.evcollector.AppPreferences
import com.tigercode.evcollector.CollectionStatusNotifier
import com.tigercode.evcollector.CooldownAlarmScheduler
import com.tigercode.evcollector.accessibility.ChargingAccessibilityService
import com.tigercode.evcollector.recovery.DeepSeekKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun collectorCapabilities(context: Context): Map<String, Any> = mapOf(
    "accessibilityConnected" to ChargingAccessibilityService.isConnected(),
    "targetPackage" to ChargingAccessibilityService.AMAP_PACKAGE,
    "sdkInt" to Build.VERSION.SDK_INT,
    "manufacturer" to Build.MANUFACTURER,
    "model" to Build.MODEL,
    "fleetStopSupported" to true,
    "remoteDeviceControl" to 1,
    "remoteMapRestart" to 1,
    "health" to runCatching { DeviceHealth.sample(context) }.getOrDefault(emptyMap()),
    "nonformalPileDetails" to 1,
    "nonformalMode" to AppPreferences.isNonformalMode(context),
    "collectionRunning" to AppPreferences.isScanning(context),
    "collectionMode" to when {
        AppPreferences.isNonformalMode(context) -> "NONFORMAL_DETAIL"
        !AppPreferences.isLocalQueueMode(context) && !AppPreferences.isMonitorMode(context) -> "DEVICE_DISPATCH"
        else -> "OTHER"
    },
    "deepSeekRecoveryTelemetry" to true,
    "deepSeekRecoveryEnabled" to DeepSeekKeyStore.isConfigured(context),
) + plannedRest(context) + switchCapabilities(context)

// ANDROID_ID is scoped to the signing key, user and handset. Never pair by model or device-code suffix.
private fun switchCapabilities(context: Context): Map<String, Any> = runCatching {
    val pm = context.packageManager
    val id = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
    if (id.isNullOrBlank() || id == "9774d56d682e549c" ||
        pm.checkSignatures(context.packageName, "com.tigercode.evcollector") != android.content.pm.PackageManager.SIGNATURE_MATCH ||
        pm.getLaunchIntentForPackage(ChargingAccessibilityService.AMAP_PACKAGE) == null) return emptyMap()
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest("collector-switch-v1:$id".toByteArray())
    mapOf<String, Any>("collectorSwitch" to 1, "peerWake" to 1, "phonePair" to digest.joinToString("") { "%02x".format(it) })
}.getOrDefault(emptyMap())

private fun plannedRest(context: Context): Map<String, Any> {
    val state = AppPreferences.baiduWorkRestState(context)
    val rest = if (state?.phase == BaiduRestPhase.RESTING) BaiduWorkRestPolicy.remainingMs(state, SystemClock.elapsedRealtime()) else 0L
    val cooldown = AppPreferences.pacingCooldownUntil(context) - System.currentTimeMillis()
    val remaining = maxOf(rest, cooldown)
    if (remaining <= 0L) return emptyMap()
    return mapOf("plannedRestKind" to (if (rest >= cooldown) "BAIDU_REST" else "COOLDOWN"),
        "plannedRestSeconds" to (remaining + 999L) / 1000L)
}

class FleetStoppedException : CancellationException("收到全部停止指令")

object FleetControlClient {
    fun api(context: Context): ServerApi =
        RetrofitClient.serverApi(AppPreferences.serverUrl(context), context, controlPlane = true)

    // Refreshing authentication never resumes a stopped device; only resumeManually does that.
    suspend fun control(context: Context, api: ServerApi, allowRegistration: Boolean = true): FleetControlDto {
        val response = if (allowRegistration) {
            DeviceRegistrationClient.authenticated(context) { api.deviceConfig() }
        } else {
            check(AppPreferences.deviceToken(context).isNotBlank()) { "等待设备注册" }
            api.deviceConfig()
        }
        val control = response.fleetControl
        check(control?.supported == true) { "服务器尚未部署全部停止功能，请先更新服务器" }
        return control
    }

    // Called only from a user click, never from automatic recovery or polling.
    // True means the caller owns startup. An accepted command is run only by DeviceCommandProcessor.
    suspend fun resumeManually(context: Context, standardCollection: Boolean): Boolean {
        val api = api(context)
        val control = control(context, api, allowRegistration = true)
        check(control.releaseComplete) { "全停任务仍在释放，请稍后再开始" }
        val command = control.manualStart(standardCollection && ChargingAccessibilityService.isConnected())
        val generation = FleetGenerationRequest(control.stopGeneration)
        repeat(4) { attempt ->
            try {
                if (command != null) {
                    val result = api.manualCommand(command).command
                    check(result.status == "QUEUED" || result.status == "APPLIED") { "指令已取消或执行失败，请重新开始" }
                    val message = if (result.switching) "已申请同机切换，等待另一端停止并归还任务" else "已提交开始采集指令"
                    AppPreferences.setRemoteStatus(context, message)
                    AppPreferences.appendLog(context, message)
                    DeviceCommandClient.pollNow()
                    return false
                }
                val resumed = api.resumeDevice(generation).fleetControl
                check(resumed?.supported == true && resumed.releaseComplete && !resumed.stopRequired &&
                    resumed.stopGeneration == control.stopGeneration
                ) { "停采状态已变化，请重新点击开始" }
                return true
            } catch (error: HttpException) {
                if (error.code() != 409) throw error
                val reason = runCatching { JsonParser.parseString(error.response()?.errorBody()?.string().orEmpty())
                    .asJsonObject.get("detail")?.asString }.getOrNull()
                if (reason != "SWITCH_PEER_BUSY") {
                    error(reason?.takeIf { it.length <= 100 && it.any { c -> c in '一'..'龥' } }
                        ?: "停采状态已变化或任务仍在释放，请稍后重新开始")
                }
                if (attempt == 3) error("同机另一端仍在采集或归还任务，请确认另一端已停止后重试")
                delay(1_500L)
                val fresh = control(context, api)
                check(fresh.stopGeneration == control.stopGeneration && fresh.releaseComplete &&
                    fresh.deviceCommand?.commandId == control.deviceCommand?.commandId
                ) { "期间收到新的调度指令，请确认后再开始" }
            }
        }
        error("同机另一端尚未停止")
    }

    // Only a button click sends this. A remote STOP, a service shutdown or a cooldown must never echo a STOP.
    suspend fun reportManualStop(context: Context) {
        if (AppPreferences.deviceToken(context).isBlank()) return
        try {
            api(context).manualCommand(ManualCollectionRequest("STOP"))
            DeviceCommandClient.pollNow()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AppPreferences.appendLog(context, "本机已停止，未能向服务端确认停止，请检查调度状态")
        }
    }

    fun markStopped(context: Context) {
        AppPreferences.setScanning(context, false)
        CooldownAlarmScheduler.cancel(context)
        val message = "收到服务端停采指令，本机已停止；可在监控台或手机上重新开始"
        AppPreferences.setRemoteStatus(context, message)
        AppPreferences.appendLog(context, message)
        CollectionStatusNotifier.show(context, message)
    }

    suspend fun stopAndAcknowledge(context: Context, api: ServerApi, generation: Long) {
        markStopped(context)
        withContext(NonCancellable) {
            withTimeoutOrNull(2_500L) {
                try {
                    api.acknowledgeStop(FleetGenerationRequest(generation))
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Claim permission remains revoked even if the acknowledgement cannot arrive.
                }
            }
        }
    }

    suspend fun requireAllowed(context: Context, api: ServerApi) {
        val control = control(context, api)
        enforceFleetPermission(control) { generation -> stopAndAcknowledge(context, api, generation) }
    }
}

/** Authentication refresh must still pass the fleet stop/release gate before opening the map. */
internal suspend fun enforceFleetPermission(control: FleetControlDto, stop: suspend (Long) -> Unit) {
    if (control.stopRequired || !control.releaseComplete) {
        stop(control.stopGeneration)
        throw FleetStoppedException()
    }
}
