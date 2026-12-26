# OBD BRZ Gauge

> 📖 Full documentation index: [project README](../README.md) · 中文说明: [README.zh-CN.md](README.zh-CN.md)

## Overview

OBD BRZ Gauge is an ESP-IDF based round dashboard project for the Waveshare ESP32-S3-Touch-LCD-1.85 development board. It connects to an ELM327-compatible BLE OBD adapter, reads vehicle data, and renders the information on a round touch display using LVGL.

## Status

- Hardware platform: Waveshare ESP32-S3-Touch-LCD-1.85
- Software stack: ESP-IDF 5.5.3, LVGL 8
- Protocol path: BLE + ELM327; the exposed ZC6/ZD8 profiles both use one serial OBD/PID request-response path
- Exposed vehicle profiles: ZC6 and ZD8; legacy profiles remain frozen in source only
- Multi-gauge: one master + multiple slaves linked over ESP-NOW
- Validation status: ZD8 6MT is road-adapted; ZC6 6MT still requires road validation

## Features

- BLE scan and connection for ELM327-compatible adapters
- **Single-path ZC6/ZD8 polling**: neither exposed profile enters ATMA, avoiding ELM327 switching delays between OBD requests and CAN monitoring
- **ZC6 oil temperature**: retains the FA20-specific Toyota Mode 21 request while other common values use OBD PIDs
- **Custom boot logo & boot media playback**: configurable boot logo with multi-block animation, SPIFFS-mounted bootmedia partition for rich startup sequences
- **Unified vehicle configuration system**: compile-time `vehicle_custom_config.h` for per-vehicle thresholds, warnings, and gauge ranges
- Real-time display for RPM, speed, coolant/intake/oil temperature, oil pressure, turbo boost, throttle, engine load, battery voltage, gear (prefers CAN-decoded precise gear when available, falls back to RPM/speed estimate), and related values
- "NO SIGNAL" indicator on the gauge pages when BLE/ESP-NOW data goes stale
- Vehicle profile selector: per-car gear ratios (up to 8-speed), oil-temp strategy, turbo boost, and per-vehicle protocol lock when needed
- Manufacturer oil-temp paths beyond standard PID 01 5C: Toyota/Subaru Mode 21, Mazda Mode 22, MINI/BMW Mode 22, BMW F-series Mode 22 44 02
- Configurable pointer (needle) gauge page with swipe-down data-source selection
- **RPM over-limit flash warning**: configurable threshold, background image flashes red when RPM exceeds the limit
- **Brake-temp / oil-pressure alarm throttle**: those two alarms are rate-limited to once every 30 seconds
- **Triple-gauge startup animation**: three boards display "RACE / AS / ONE" in sequence over ESP-NOW synchronized intro
- Robust connection handling: waits for BLE notify subscription, re-initializes on every reconnect, and self-heals (re-init + auto reconnect) when data stalls — no manual reconnect needed after ignition
- Multi-gauge over ESP-NOW: a master reads OBD and broadcasts; slaves display the same data with no extra OBD load; role is chosen in settings; startup sweep is synchronized; slaves show the master name
- Optional custom boot logo via a compile-time switch
- LVGL touch UI exported from SquareLine-based assets
- User configuration and fuel-trip records are persisted in NVS; legacy generic mileage statistics remain runtime-only. Full trip records can be resumably synchronized to the Android companion over BLE.

## Multi-Gauge

An ELM327 BLE adapter accepts only one client, so multiple gauges cannot each connect to it. Instead, one board is the **master** (keeps the BLE + ELM327 link and reads OBD) and the others are **slaves**. The master broadcasts the parsed data cache over ESP-NOW; slaves render it with no extra OBD load. Flash the same firmware to every board and pick the role in Settings → swipe down → MULTI-GAUGE (reboot to apply). The master's BLE/WiFi coexist on the ESP32-S3; slaves run ESP-NOW only.

Pairing is done over real BLE, not a blind "bind whatever I last heard" button: once a board is set to MASTER, it advertises as `SkyGauge-XXYY` (a per-device suffix so multiple masters at a meet don't collide). An unbound slave boots straight into a "FIND MASTER" scan screen (the same screen used to pick an OBD adapter), lets you pick the right master from the list, and remembers it — every following boot skips the scan and goes straight to the gauge display.

## Repository Layout

- [firmware/main/app_main.c](../firmware/main/app_main.c): application entry, LVGL initialization, BLE startup, task startup
- [firmware/main/app_obd_dsp](../firmware/main/app_obd_dsp): runtime OBD data cache, vehicle profiles, CAN frame decoders, mileage statistics, boot media playback, and vehicle custom config
- [firmware/main/bsp_obd_dsp](../firmware/main/bsp_obd_dsp): board support package, BLE client, NVS, LCD, touch, I2C (ESP-IDF 5.5 new API), IO expander, and ESP-NOW link drivers
- [firmware/main/export_path](../firmware/main/export_path): UI source exported from the design tool (SquareLine)
- [firmware/bootmedia](../firmware/bootmedia): boot animation media blocks (SPIFFS partition source)
- [hardware/models](../hardware/models): open-source 3D printable files (housing, gauge pods, brackets)
- [tools](../tools): helper scripts (image conversion, boot block builder)
- [firmware/release](../firmware/README.md#legacy-release-directory): pre-compiled firmware binaries for flashing
- `firmware/managed_components`: dependencies pulled by the ESP-IDF component manager

## Requirements

- ESP-IDF 5.5.3 or newer
- Python environment and ESP-IDF toolchain
- USB cable for flashing
- An ELM327-compatible BLE OBD adapter

Dependencies are declared in [firmware/main/idf_component.yml](../firmware/main/idf_component.yml), including:

- lvgl/lvgl
- espressif/esp_lcd_touch
- espressif/button
- espressif/knob

## Build and Flash

```bash
idf.py -C firmware set-target esp32s3
idf.py -C firmware build
idf.py -C firmware -p PORT flash monitor
```

During the first build, ESP-IDF may download missing components into the managed_components directory.

## Pre-compiled Firmware

Ready-to-flash binaries are provided under `firmware/release/`:

| File | Description |
|------|-------------|
| `bootloader/bootloader.bin` | Bootloader |
| `partition_table/partition-table.bin` | Partition table |
| `ota_data_initial.bin` | OTA data initial partition |
| `obd_brz_gauge.bin` | Application firmware |
| `bootmedia.bin` | Boot animation media partition |
| `flash_address_map.txt` | Flash address map |

Flash all at once with esptool:

```bash
esptool.py --chip esp32s3 -p PORT -b 460800 write_flash \
  0x0 firmware/release/bootloader/bootloader.bin \
  0x8000 firmware/release/partition_table/partition-table.bin \
  0xf000 firmware/release/ota_data_initial.bin \
  0x20000 firmware/release/obd_brz_gauge.bin \
  0x620000 firmware/release/bootmedia.bin
```

## Porting Notes

1. The current board support code is tailored for the Waveshare ESP32-S3-Touch-LCD-1.85.
2. If you change the display, touch controller, IO expander, or pin mapping, review the drivers under [firmware/main/bsp_obd_dsp](../firmware/main/bsp_obd_dsp).
3. If you use another vehicle or another OBD adapter, verify BLE services, characteristics, command formatting, and response parsing again.
4. UI assets are located under [firmware/main/export_path](../firmware/main/export_path) and can be edited further.

## Changelog

See [CHANGELOG.md](../CHANGELOG.md) — it is the single source of truth for
both languages. It used to be duplicated across three README files.

## Known Limitations

- Vehicle data is currently verified only on Subaru BRZ ZC6
- Not all ELM327-compatible adapters are guaranteed to behave the same way
- Not all vehicles return identical PID data or response formats
- Different ESP-IDF versions may require minor driver or dependency adjustments

## 3D Models (Open Source)

The `hardware/models/` directory contains open-source 3D printable files:

| File | Description |
|------|-------------|
| `hardware/models/esp32_1.85_weixue/housing.stl` | ESP32-S3-Touch-LCD-1.85 board housing |
| `hardware/models/Subaru/brz_zc6/triple_gauge_pod.stp` | BRZ ZC6 triple gauge pod (3× 1.85" round) |
| `hardware/models/Subaru/brz_zc6/passenger_dashboard_scan.stl` | BRZ ZC6 passenger dashboard scan (for fitting reference) |
| `hardware/models/mazda/mx5_nd/air_vent_bracket.stl` | MX-5 ND air vent mount bracket |

Chinese documentation is available at [README.zh-CN.md](README.zh-CN.md), and the project root README is at [../README.md](../README.md).
