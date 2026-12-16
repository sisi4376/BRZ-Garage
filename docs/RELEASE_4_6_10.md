## 下载与部署

- [Android 8.0+ · BRZ Garage 4.6.10（211）](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-Garage-v4.6.10-debug.apk)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-Garage-v4.6.10-debug.apk.sha256)）。从 4.6.9 升级可直接覆盖安装，仪表已是 4.1.7-beta.1 时无需重刷。
- [Windows 10/11 x64 · 一键烧录包 r4 · 内置 4.1.7-beta.1](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-Garage-Flasher-v4.1.7-beta.1-r4-Windows-x64.zip)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-Garage-Flasher-v4.1.7-beta.1-r4-Windows-x64.zip.sha256)）。新板首次安装或需要有线恢复时使用，解压后按包内说明操作。
- [独立 OTA 镜像 4.1.7-beta.1](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/obd_brz_gauge.bin)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/obd_brz_gauge.bin.sha256)） 和 [固件清单](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/latest.json) 供手动升级或核对。App 已内置同一镜像，首次安装请使用一键烧录包。
- 可选采集与回放工具包括 [Android OBD Studio 1.0.0-beta.16（16）](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-OBD-Studio-Android-v1.0.0-beta.16.apk)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-OBD-Studio-Android-v1.0.0-beta.16.apk.sha256)） 和 [Windows OBD Studio 1.9](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-OBD-Studio-v1.9.exe)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.6.10/BRZ-OBD-Studio-v1.9.exe.sha256)）。日常使用仪表无需安装。
- [鸿蒙原生版 0.6.13（613）源码](https://github.com/sisi4376/BRZ-Garage/tree/v4.6.10/harmony_app) 已同步。没有通用签名的公开 HAP。

**升级顺序**　先导出数据备份，再覆盖安装手机端。旧固件用户请在停车并保持供电稳定时进入“仪表固件更新”，按提示连接仪表热点，重启后确认版本为 4.1.7-beta.1。新板首次烧录前请确认是支持的 1.75 英寸 AMOLED、16 MB Flash 机型，并保留工具生成的备份。两款 OBD Studio 均可独立使用，按需下载。

## v4.6.9 到 v4.6.10 Beta

[完整源码差异](https://github.com/sisi4376/BRZ-Garage/compare/v4.6.9...v4.6.10) 从上一公开版 v4.6.9（`d1ec9ba`）起计算，包含中间测试版的取景和采集更新。

| 组件 | v4.6.9 | v4.6.10 |
| --- | --- | --- |
| BRZ Garage Android | 4.6.9（209） | 4.6.10（211） |
| 鸿蒙原生源码 | 0.6.12（612） | 0.6.13（613） |
| OBD Studio Android | 1.0.0-beta.15（15） | 1.0.0-beta.16（16） |
| OBD Studio Windows | 1.8 | 1.9 |
| 仪表固件与 Windows 一键烧录包 | 4.1.7-beta.1 / r4 | 4.1.7-beta.1 / r4，沿用原包 |

### Android 与鸿蒙的开机画面取景

- 在“仪表设置 → 开机动画自定义”选择图片、GIF 或视频后，先在圆屏中取景。动图和视频用中间帧定位，整段采用同一取景，保存后可预览播放效果。
- “居中铺满”恢复原来的 100% 居中裁切。“完整显示”让四角都进入圆屏。双指或滑杆可继续缩小到完整显示的四分之一，或放大到铺满比例的 8 倍。拖动画面选择局部，空白处显示黑色。
- 导入时按取景范围从原素材取样，再转换成 320 × 320 静音画面。视频和 GIF 最长 10 秒，每秒 10 帧，静态图片显示 2 秒。选中旧素材可用“调整取景 · 另存为”保留原版本。旧副本只含已转换的画面，找回裁掉的部分或需要更高清的局部时请重新导入原文件。
- 选择“应用到仪表”才会写入，也可恢复默认图片。请停车后操作，写入期间暂停采集并重启仪表。开机播放时连接和采集照常在后台进行，轻触可跳过，不点击会播完。

### Android 与 Windows OBD Studio

- 全量模式通过 `7DF / 0100` 发现应答模块，最多尝试 3 次。发动机 `7E0` 仍逐项查询全部 256 个标准 PID，包括位图未声明的项目。`7E1` 至少检查 15 项，发现应答或有效项后查满 256 项。`7E2–7E7` 按发现结果追加标准探测。
- 增强候选从 2 个地址的 62 条扩展到 9 个地址的 127 条。保留 `7A2/7A3`，加入 `7E0/7E1/7B0/7C0/753/746/750`。各模块独立配置接收过滤和多帧流控，校验响应标识、最小长度和完整性。适配器拒绝 `750` 的扩展寻址配置时记录原因，恢复普通寻址后继续。其他必要配置失败、链路超时或取消时保留已采片段并停止。
- 标准模块增加车辆信息、故障码和冻结帧等只读快照，发动机另查 Mode 06 自检和附加冻结帧，部分模块读取厂家支持页。快照仅采一次。无数据和否定回复保留原文，只有有效的实时项目进入持续采集。手动额外请求仍发往发动机。
- 全量采集从探测结束后开始计时，默认 600 秒。Android 一键任务由两段各 5 分钟改为全量 10 分钟、所选车型轮询 5 分钟，分段保存记录与摘要。高级手动全量留空默认 600 秒，填 0 手动停止。Windows 图形版可提前停止，命令行和 PowerShell 启动器未指定时长时沿用所选模式的默认值。
- 两端更新采集选项、进度及日志。Windows 调整数据显示列宽和统计换行。JSONL 增加应答地址、模块探测结果、跳过原因、按地址统计的探测次数及实际轮询清单。同一命令按模块分别记录、显示和回放，增强原始值不计入标准油耗和里程。BLE 模拟器和自动测试同步覆盖新增的寻址与采集流程。[查看探测清单](https://github.com/sisi4376/BRZ-Garage/blob/v4.6.10/docs/OBD_RECORDER.zh-CN.md#多模块探测清单)

### 兼容性与验证范围

- 沿用 v8 数据迁移和现有开机素材格式，手机端覆盖安装无需重新制作已存素材。向 Android 4.6.8 迁移时请在鸿蒙端导出 v7 兼容包。OBD Studio 可读取旧录制文件。
- 两个 Android APK 已构建，签名分别与上一版一致。鸿蒙已完成未签名 HAP 构建，185 项测试和跨端迁移检查通过。Android 模拟器在取景测试版验证了图片、GIF、视频的取景、另存及超时限制。采集工具通过 31 项 Python 测试。
- 仪表固件、分区和烧录工具没有改动。已核对 Android、鸿蒙本地构建、独立 OTA 与 r4 烧录包中的固件一致。未进行新一轮真机刷写、实车蓝牙联调或鸿蒙真机验证。增强候选的车型适用性、接收地址及挡位等字段含义仍需实车确认。
