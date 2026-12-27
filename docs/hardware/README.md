# 1.75 英寸 AMOLED 仪表接口

- 开发板用 Waveshare ESP32-S3-Touch-AMOLED-1.75-G、1.75-B 或 1.75，配 466 × 466 屏、16 MB Flash 和 8 MB PSRAM。1.75-G 为未来 GPS 和定位扩展预留硬件。
- 车辆端使用兼容 ELM327 的 BLE OBD-II 适配器。首次烧录使用支持数据传输的 USB 线。
- [板型配置](../../config/boards/amoled175.json)与[分区表](../../firmware/partitions.csv)对应本工程的构建目标。

| 接口 | 用途 | 对应实现 |
| --- | --- | --- |
| BLE 中心设备 | 连接 ELM327 兼容 OBD 适配器 | [ELM327 客户端](../../firmware/main/bsp_obd_dsp/elm327_ble_client.c) |
| BLE 外设 | 手机授时、行程同步和设置 | [GATT 接口](../../PROTOCOL.md) |
| Wi-Fi AP | 手机请求 OTA 后传输固件 | [HTTP 接口](../../protocol/wifi-ota/http.json) |
| USB | 烧录、串口与供电模式选择 | [USB 模式](../../docs/USB_DATA_MODE.md) |
| GNSS | 1.75-G 使用板载 I²C，普通版和 B 版使用 UART2 RX（GPIO18）接收外部模块 TX，信号地共地 | [接收与授时](../../firmware/main/app_obd_dsp/gnss_time.c) |

[显示与触摸控制器](../../docs/AMOLED_175_PORT.md) · [板型参数](../../config/boards/amoled175.json)
