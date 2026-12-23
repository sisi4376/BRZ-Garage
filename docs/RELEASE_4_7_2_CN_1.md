## 下载与部署

- [Android 8.0 及以上 · BRZ Garage 4.7.2-cn.1（228）](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-v4.7.2-cn.1-debug.apk)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-v4.7.2-cn.1-debug.apk.sha256)）。可从同签名 4.7.1 覆盖安装。使用本次更新无需重刷仪表。
- [Windows 10 / 11 x64 一键烧录包 r4 · 内置 4.1.8-beta.1](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-Flasher-v4.1.8-beta.1-r4-Windows-x64.zip)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-Flasher-v4.1.8-beta.1-r4-Windows-x64.zip.sha256)）。供新板首次烧录或有线恢复。确认是支持的 1.75 英寸 AMOLED、16 MB Flash 机型，解压后按包内说明操作并保留备份。
- 可选的 [4.1.8-beta.1 OTA 镜像](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/obd_brz_gauge.bin)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/obd_brz_gauge.bin.sha256)）与[固件清单](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/latest.json)供手动更新或核验。App 已内置同一镜像。首次烧录需用完整烧录包。
- 可独立安装 [Android OBD Studio 1.0.0-beta.17（17）](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-Android-v1.0.0-beta.17.apk)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-Android-v1.0.0-beta.17.apk.sha256)）和 [Windows OBD Studio 1.9](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-v1.9.exe)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-v1.9.exe.sha256)）进行采集与回放。日常使用仪表无需安装。
- [鸿蒙原生版 0.6.25（625）源码](https://github.com/sisi4376/BRZ-Garage/tree/v4.7.2-cn.1/harmony_app) 随版本提供，暂无通用签名的公开 HAP。

**升级顺序**　先导出数据备份，再覆盖安装 App，进入「车辆设置 → 3D 车辆」开启显示。已用 4.1.8-beta.1 的仪表无需更新。新板用户解压上方 Windows 包完成首次烧录，再连接 App。旧版单表如需升级，停车并保持供电稳定，在「仪表固件更新」中按提示操作。**该固件仅支持单表，依赖主从联动的用户请保留原有固件。**

## 从 v4.7.1 到 v4.7.2-cn.1 Beta

[查看本次完整源码差异](https://github.com/sisi4376/BRZ-Garage/compare/v4.7.1...v4.7.2-cn.1)。上一公开版为 v4.7.1（`5efe8ab`）。Android 从 4.7.1（227）更新至 **4.7.2-cn.1（228）**，鸿蒙源码从 0.6.24（624）更新至 0.6.25（625）。

### 中规车型与车漆

- 在「车辆设置 → 3D 车辆」中，通过「车漆」「外饰」「版本」切换设置。Android、鸿蒙和网页预览统一按中国大陆销售车型展示，切换版本时同步刷新预览和可选配件。
- **ZD8 新增 2026 STI Sport 锋芒限量版**。整车使用竞速黄，搭配黑色镜壳、鲨鱼鳍、BRZ 尾标、18 英寸十辐轮毂和前后 STI 标识。也可在「自选外观」里单独使用竞速黄，搭配自选轮毂和标识。
- **ZC6 提供六种中规外观**，包括 2013 款、2015 款、2017 type-S、2017 type-RS、2017 黄色特装版和 2020 type-RS。2017 黄色特装版的鲨鱼鳍调整为黑色，与黑色镜壳呼应。车漆选项更新为「亮黄色」。首次使用或旧配置无法匹配时显示 2013 款，保留自选车漆与卡钳设置。
- 两款黄色特别版统一显示固定搭配，隐藏会冲突的改色与选装项，仍可调整亮面或哑光质感及卡钳颜色。切回自选外观或其他年款后恢复原有搭配。ZD8 的前后 STI 标识、鲨鱼鳍、镜壳、type RS 轮毂和快速搭配仍可独立设置。
- 为不同车色分别调整底色、金属感、表面粗糙度和反射强度。调整车门补光、车肩和车顶高光，减轻银色车漆的蓝色偏色。保留原有选色记录。车色和年款细节为屏幕模拟，外观选择不改变车辆、变速箱或仪表配置。
- 精简离线模型、轮胎与制动组件，更新两端打包清单、网页试装和手机布局预览，补充版本切换、原有选项恢复及资源一致性检查。

### 升级与兼容性

- 同签名 Android 用户可从 4.7.1 覆盖安装，建议先导出备份。数据库、行程与账本、仪表通信、v8 数据迁移格式均未改变。车色和漆面可随数据包迁移，版本、外饰与明亮背景在本机保存。
- 仪表 4.1.8-beta.1、Windows 一键烧录包 r4、Android OBD Studio 1.0.0-beta.17（17）和 Windows OBD Studio 1.9 均沿用 v4.7.1 的相同附件。已有用户无需重刷仪表或重装采集工具。

### 验证范围

- 已核验 228 号 APK 的版本、签名、大小和 SHA-256。Android 与鸿蒙构建通过，两端 19 个 3D 资源、车牌字形一致。两个客户端、独立 OTA 与烧录包内的固件一致。
- 23 项 Android 首页测试、30 项 3D 交互与配件测试、189 项鸿蒙测试及两端数据迁移检查通过。使用 APK 内的渲染资源在 Chromium 验证了六种 ZC6 外观、旧设置回退、锋芒限量版切换与自选搭配恢复、八向滑动、四向顶视和轮毂特写。
- 本次未做实体手机长时间运行、实车采集、仪表刷写或 OTA 复测。实际显示效果与性能取决于设备和 WebGL 支持。
