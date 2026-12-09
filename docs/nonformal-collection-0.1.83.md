# 百度采集 0.1.83：名单外站点采集

本版本新增「采集名单外站点（百度先采）」入口，要求本次进入电桩详情列表，读取完整编号与状态，并采集有效分时或明确全天统一电价。每站只领取一次，未找到站点或缺任一必需数据时转高德一次。

正式名单按站点身份排除；独立有限批次保留进度，完成后不自动重开。原正式名单入口仍可使用。

需要先部署 AXXXt/amap-charging-station-crawler 的 codex/collector-monitor-device-control-20261125 分支中的配套调度代码。详细部署和数据更新规则见该仓库 dev-docs/releases/20261209-nonformal-pile-details/README.md。高德配套版本为 0.1.42.32。

版本：0.1.83 / versionCode 84 / parser 1.1.38。

本次 core 单元测试及 Debug 构建通过，并已在连接手机覆盖安装；生产服务端尚未部署，真实入库链路待部署后核验。
