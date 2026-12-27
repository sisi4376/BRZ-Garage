# 仪表与客户端通信

## 建立连接

仪表同时连接 OBD 适配器和手机。手机按服务发现特征，先授时，再读取设备清单与功能所需的报文头。不同服务可以使用相同的特征编号，须结合服务 UUID 识别。

| 服务 | 特征 | 用途 |
| --- | --- | --- |
| `0x1FFA` | `0x0001`、`0x0002` | 设备清单、手机授时 |
| `0x1FFA` | `0x0003` 到 `0x0005` | 行程元数据、控制、记录 |
| `0x1FFA` | `0x0006`、`0x0007` | 车辆快照、仪表设置 |
| `0x1FFA` | `0x000F` | 鸿蒙独立授时 |
| `0x1FFA` | `0x0011` 到 `0x0013` | 页面布局、扩展设置、胎压页车图 |
| `0x1FFB` | [更新特征](protocol/ble/gatt.json) | 进入 OTA、查询状态 |

## 数据版本与兼容

[完整特征表](protocol/ble/gatt.json) 和 [各报文版本、字节数](protocol/compatibility.json) 对应当前固件。设备使用特征发现和各报文的版本、长度与能力标志决定可用功能。没有统一的全局协议握手。客户端只解析支持的格式，遇到未知版本或长度时停止相应操作。

报文为小端序。[车辆快照和行程记录](protocol/schemas/packets.json) 列出了各字段偏移与类型。校验使用 CRC16-CCITT，初值 `0xFFFF`，多项式 `0x1021`。先读游标与元数据，再分批接收记录，校验并持久化后确认。参见[行程协议](protocol/TRIP_BLE_SYNC.md)和[控制命令示例](protocol/fixtures/trip-control.json)。

使用蓝牙控制进入 OTA，手机再通过仪表热点访问 [HTTP 更新接口](protocol/wifi-ota/http.json)。[集成说明](protocol/INTEGRATION.md)提供交互细节。

在仓库根目录运行 `python scripts/check_protocol.py` 和 `python tests/test_protocol_contract.py`，可对照[服务端实现](firmware/main/bsp_obd_dsp/racechrono_ble_diy.c)核对版本、UUID、分区和报文布局。
