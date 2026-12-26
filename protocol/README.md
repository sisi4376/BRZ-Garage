# BRZ Garage 仪表接口

[版本与长度](compatibility.json) 记录当前固件发出的数据格式。文件里的 `format` 是清单格式号。连接后优先给仪表授时，再根据 GATT 特征、各数据包版本和能力标志选择功能。旧仪表可支持其中一部分功能。

- [BLE 服务与特征](ble/gatt.json) 按服务区分 UUID。普通连接使用 `0x1FFA`，更新控制使用 `0x1FFB`。
- [车辆快照 v2 和历史行程 v3](schemas/packets.json) 的每项依次为字节偏移、整数类型和字段名。CRC16-CCITT 初值为 `0xFFFF`，多项式为 `0x1021`，覆盖校验字段前的全部字节。快照油量无效时为 `0xFFFF`。
- [行程同步](../docs/TRIP_BLE_SYNC.md) 使用小端序。读完行程、校验并持久化成功后才能确认。见[游标和确认命令样例](fixtures/trip-control.json)。
- [Wi-Fi 更新接口](wifi-ota/http.json) 列出 HTTP 方法和路径。手机通过蓝牙请求进入更新模式，再连接仪表热点，详见[集成说明](../docs/APP_INTEGRATION.md)。
- [板型参数](../config/boards/amoled175.json) 描述该工程所用的 1.75 英寸 AMOLED 镜像。板型与分区按设备清单复核。

从工程根目录运行 `python scripts/check_protocol.py`，可离线对照固件定义、分区表和接口清单。检查不需要连接仪表。
