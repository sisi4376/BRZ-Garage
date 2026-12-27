# BRZ Garage 仪表开发

| 要做的事 | 入口 |
| --- | --- |
| 确认开发板、供电和接口 | [硬件与接线](hardware/README.md) · [1.75 英寸板型](AMOLED_175_PORT.md) · [构建配置](../config/project.json) |
| 编译、校验和烧录 | [固件工程](../firmware/README.md) · [烧录器](../tools/flasher/使用说明.txt) |
| 调整仪表显示 | [主题格式](THEMING.md) · [固件主题](../firmware/themes/README.md) · [性能监控](PERFORMANCE_MONITOR.md) |
| 在电脑上验证 | [LVGL 模拟器](../simulator/README.md) · [浏览器预览](../simulator/preview/README.md) · [TCP 适配器](ELM327_EMULATOR.md) |
| 用电脑模拟蓝牙 OBD 适配器 | [BLE 模拟器](OBD_BLE_SIMULATOR.md) |
| 检查车型和采集 | [车辆配置](VEHICLE_CONFIG.md) · [协议识别](AUTO_PROTOCOL_DETECTION.md) · [ZD8 协议](BRZ_ZD8_PROTOCOL_GUIDE.md) · [挡位](BRZ_ZD8_GEAR_STRATEGY.md) · [油耗](FUEL_CALCULATION.md) |
| 调试 BLE 和 OTA | [协议入口](../PROTOCOL.md) · [设备清单与升级](../protocol/INTEGRATION.md) · [行程同步](../protocol/TRIP_BLE_SYNC.md) |
| 排查设备问题 | [OBD 自检](OBD_POLL_SELF_CHECK.md) · [故障排查](OBD_TROUBLESHOOTING.md) · [USB 数据模式](USB_DATA_MODE.md) |
