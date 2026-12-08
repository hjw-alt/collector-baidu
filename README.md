# 百度充电站采集 App

基于 Kotlin 和 Android 无障碍服务的百度地图充电站采集终端。包含完整 `app`、`core` 模块，支持设备注册、共享服务端任务领取、采集状态提示、本地结果缓存与回传。

当前源码版本为 **0.1.82**（versionCode 83）。

统一发布版包含两处更新。采集 App 向监控台上报任务执行步骤、计划轮休和页面明确标注的统一电价。百度地点详情页出现“复制地点名称”或“复制地址”菜单时，App 识别菜单并优先点击上方空白处关闭，随后继续当前站点采集。

## 工程结构

- `app/`：Android 界面、无障碍操作、任务调度、采集流程、Room 本地存储与网络回传。
- `core/`：页面识别、站点名称匹配、电价及电桩解析、模型和现有单元测试。
- `gradle/`、`gradlew`、`gradlew.bat`：Gradle Wrapper。

共享调度和回传后端需要单独部署，本仓库仅包含手机端。接口定义见 `app/src/main/java/com/tigercode/evcollector/network/ServerApi.kt`。

## 构建

使用 JDK 17、Android SDK Platform 35。可以在 Android Studio 中打开本目录，等待 Gradle 同步后构建；本机 SDK 路径由 IDE 写入不提交的 `local.properties`。

Windows：

```powershell
.\gradlew.bat :app:assembleDebug
```

macOS / Linux：

```sh
./gradlew :app:assembleDebug
```

APK 输出路径：`app/build/outputs/apk/debug/app-debug.apk`。

## 运行配置

1. 安装 App，在系统设置中启用本 App 的无障碍服务。
2. 在界面填写自己的服务端地址、设备激活码和设备名称并保存。
3. 点击“开始设备调度”，由服务端分配任务；已部署的服务端负责控制任务名单及循环轮次。

公开源码默认地址 `https://collect.example.com/` 只是占位符，激活码默认留空，需要使用实际部署配置。APK 不直接连接业务数据库。

## 广告遮挡处理

采集时优先识别充电券包广告的关闭控件；Android 11 及以上还支持在本机通过屏幕图像定位带圆圈的 ×，同时核对暗色遮罩、白色券卡与橙色购买条。识别后点击关闭并重新确认；仍有广告时最多补点一次，再继续当前站点。图像仅在内存中识别，不保存、不上传。普通页面轮询限频检查，列表、联想、切换城市与价格入口的关键点击前重新检查。Android 10 及以下仅使用节点识别。

## 采集逻辑与逐枪页面

当前日常循环读取站点详情卡片的空闲、忙碌、总数及电价，然后继续查找分时电价；不会默认进入逐枪页面滚动采集静态明细。

- `app/src/main/java/com/tigercode/evcollector/engine/CollectionEngine.kt`：主流程；`collectPileCardSummaries()` 负责读取首页卡片状态，之后进入分时电价流程。
- `core/src/main/kotlin/com/tigercode/evcollector/core/parser/BaiduChargingPileParser.kt`：保留逐枪页面识别、“全部”Tab 定位、逐枪明细解析及合并方法。
- `app/src/main/java/com/tigercode/evcollector/accessibility/ChargingAccessibilityService.kt`：保留电桩详情入口点击和详情页滚动方法。

补充特定站点进入逐枪页的逻辑时，可从主流程接入已有解析与无障碍方法，读取完成后返回站点详情，再继续采集分时电价。

## 公开版本范围

完整保留手机端的业务逻辑、资源、模块配置及现有测试源码。线上服务地址、默认激活码、本地 SDK 路径、构建缓存、调试备份及业务任务清单不随公开源码分发；`app/src/main/assets/baidu_tasks.json` 为 `[]` 占位文件。本地离线采集需要自行提供任务，服务端调度模式从服务端领取任务。

## 当天分时电价复用（0.1.61）

同一站点、同一地图平台的任务领取响应可以携带 `dailyTariff`。北京时间当天已有完整方案、实际采集距今不足6小时，且页面当前价与当前时段总价一致时，复用分时方案并继续读取实时电桩卡片状态。跨日、方案缺失或不完整、价格无法校验、价格不一致或满6小时后，重新打开分时电价完整读取。复用时保留 `priceScheduleCapturedAt`，不会改写为本次观察时间。服务端不返回缓存时回退完整读取流程。

配套共享采集服务端位于 `AXXXt/amap-charging-station-crawler` 仓库的 `master` 分支：同步 `api_server.py`、`site_exploration_bridge.py`、新增 `daily_tariff_policy.py` 并重启 API。手机端每轮直接读取快充、超充、慢充卡片的空闲数和总数，不点击卡片进入逐枪页面。

## 本次同步（0.1.71）

- 接入 Shizuku 授权、连接状态与百度地图后台进程关闭核验。设备调度采集支持运行两小时后释放当前任务、关闭地图并返回采集 App，休息五分钟后恢复；手动停止后重新开始会重新计时。
- 接入可选的 DeepSeek 异常恢复：规则无法处理的弹窗或采集阶段停滞时，请求受限动作建议，程序校验节点及页面后执行，确认百度地图首页后续采。
- 设备调度模式会上报 DeepSeek 响应返回的输入、输出和总 Token，供采集监控台按日统计。
- 支持向模型提供经过筛选的弹窗控件提示，并仅允许点击可确认的关闭或取消节点；API Key 由使用者在 App 内填写，经 Android Keystore 加密存储，不随源码发布。
- 补充地点名称弹窗、图片型广告、价格弹层等待和轮休策略的处理及回归测试。

配置与行为说明见 [Shizuku 地图后台控制](docs/shizuku-map-control.md) 和 [DeepSeek 异常恢复](docs/baidu-ai-recovery.md)。本仓库不包含 APK、在线设备数据或真实任务清单。
