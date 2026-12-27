# 仪表接口与固件更新

[板型参数](../config/boards/amoled175.json) · [BLE 特征表](ble/gatt.json) · [OTA 请求路径](wifi-ota/http.json)

## Device identity manifest / 设备身份清单

The firmware exposes a read-only BLE GATT service for compatibility checks:

- Service UUID: `0x1FFA`
- Characteristic UUID: `0x0001`
- Payload: UTF-8 JSON string

固件通过只读 BLE GATT 服务暴露兼容性检查信息：

- Service UUID：`0x1FFA`
- Characteristic UUID：`0x0001`
- 载荷：UTF-8 JSON 字符串

### Expected fields / 约定字段

以下为设备清单格式示例，版本、构建标识与分区以连接到的仪表为准。

```json
{
  "device": {
    "board": "Waveshare ESP32-S3-Touch-AMOLED-1.75-B",
    "variant": "obd_brz_gauge_amoled175",
    "lcd": "CO5300",
    "screen": { "w": 466, "h": 466, "bpp": 16 },
    "flash_mb": 16,
    "psram_mb": 8,
    "ota_slots": 2,
    "bootmedia_slots": 1,
    "bootmedia_format": 1
  },
  "firmware": {
    "project": "obd_brz_gauge",
    "version": "1",
    "build_tag": "main-1234-abcd1234",
    "git": "abcd1234",
    "branch": "main",
    "count": 1234,
    "built": "Aug 16 2026 12:34:56",
    "idf": "v5.5.3",
    "slot": "ota_0"
  }
}
```

The app should reject updates when any required hardware field differs from the manifest baked into the selected release.

App 必须在硬件字段与所选 release 的清单不一致时拒绝刷写。

## 手机授时与行程

连接后向 `0x1FFA` 服务的 `0x0002` 特征写入手机的 Unix 时间，使用带响应写入。载荷是 8 字节小端无符号整数，单位为秒。ELM327 使用另一条 GATT 连接。行程数据按[行程协议](TRIP_BLE_SYNC.md)读取和校验，持久化成功后才能发送累计确认。

## OTA 控制

升级前对照设备清单检查板型、屏幕、Flash 和分区。服务 `0x1FFB` 的控制特征为 `0x0001`，数据特征为 `0x0002`，状态特征为 `0x0003`。控制包以 ASCII `OTA1` 开头，紧接一个命令字节。命令 1、2、3 分别对应开始、结束、取消 BLE 传输。命令 4 请求启动 Wi-Fi OTA。详见[控制包解析](../firmware/main/app_obd_dsp/ota_update_ble.c)。

## Wi-Fi OTA

1. 经蓝牙请求升级模式，连接仪表热点。`GET /ota/discover` 返回本次会话信息，`GET /ota/info` 返回设备清单。两者为初始化接口。
2. 后续状态查询与上传使用 `X-OTA-Token` 请求头。`GET /ota/status` 返回 `state`、`received` 和 `expected`。分块上传用 `X-Offset` 标识起始位置，用 `X-Last` 标识最后一块。
3. `POST /ota/firmware` 传输应用分区镜像。`X-OTA-Size` 为镜像总字节数，`X-OTA-SHA256` 为整个镜像的十六进制摘要。接收完成后仪表校验长度与摘要、保存行程，再安装到非运行分区。写后回读校验通过才切换启动分区。上传结束后应等仪表重启，再读取设备清单确认版本。
4. 开机媒体使用 `POST /ota/bootmedia/prepare` 和 `POST /ota/bootmedia`，后者按清单、二进制的顺序传输，并通过 `X-OTA-Manifest-Size` 区分清单长度。`POST /ota/bootmedia/default` 用于恢复默认开机媒体。

完整路由见[接口表](wifi-ota/http.json)。接收、取消和断点处理见[仪表端实现](../firmware/main/app_obd_dsp/ota_wifi_server.c)。
