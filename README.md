# BRZ Garage

**为 Subaru BRZ ZD8 / ZC6 打造的 ESP32-S3 圆形 OBD 仪表**

[![ESP-IDF](https://img.shields.io/badge/ESP--IDF-5.5%2B-E7352C)](https://docs.espressif.com/projects/esp-idf/)
[![公测固件](https://img.shields.io/badge/Firmware-4.1.8--beta.1-00C853)](https://github.com/sisi4376/BRZ-Garage/releases/tag/v4.7.2-cn.1)
[![仪表源码](https://img.shields.io/badge/Source-4.1.9--beta.4-007ACC)](firmware/)
[![Android](https://img.shields.io/badge/BRZ_Garage-4.7.2--cn.1-3DDC84)](https://github.com/sisi4376/BRZ-Garage/releases/tag/v4.7.2-cn.1)
[![Status](https://img.shields.io/badge/Status-Public_Beta-orange)](#beta-公测版说明)
[![License](https://img.shields.io/badge/License-GPLv3-blue)](LICENSE)

[下载 v4.7.2-cn.1 Beta 公测版](https://github.com/sisi4376/BRZ-Garage/releases/tag/v4.7.2-cn.1) · [查看更新日志](https://github.com/sisi4376/BRZ-Garage/blob/b72c1e96e83149d7be9fb31920b621be562bf6f5/CHANGELOG.md) · [提交问题反馈](https://github.com/sisi4376/BRZ-Garage/issues/new) · [第一次烧录](#准备清单) · [💰支持项目💰](https://afdian.com/a/4822y)

> ⭐ 如果这个项目对你有帮助，欢迎在 [GitHub 项目页面](https://github.com/sisi4376/BRZ-Garage) 右上角点一个 **Star**！
>
> <img src="https://github.com/user-attachments/assets/5ba8124c-7014-402e-accd-fcd56f582a25" alt="GitHub 右上角 Star 按钮示意" width="120"> ➡️ <img width="136" alt="image" src="https://github.com/user-attachments/assets/9cc68dd4-2d80-4158-8eb6-1483d6cda77c" />

>
> 你的支持能让更多 BRZ 车友发现这个项目，也是作者持续更新的动力。

## Beta 公测版说明

**第一次安装**请先用 [Windows 一键烧录包 r4](#windows-一键烧录免安装开发环境) 给新板烧录，再[安装 BRZ Garage](#2-安装-brz-garage) 并绑定仪表。已在使用 **4.1.8-beta.1** 的车友无需为本次公测重刷仪表。公测版和当前源码版都只支持单表，使用多表联动的车友请保留原固件。

| 版本 | 仪表固件 | 配套手机端 | 使用说明 |
|---|---|---|---|
| [Beta 公测版](https://github.com/sisi4376/BRZ-Garage/releases/tag/v4.7.2-cn.1) | **4.1.8-beta.1** | Android **4.7.2-cn.1（228）**、[鸿蒙 0.6.25 源码](https://github.com/sisi4376/BRZ-Garage/tree/v4.7.2-cn.1/harmony_app) | 公开 APK 与 Windows 烧录包内置同一版固件。支持自定义表盘、开机动画和 GPS 经纬度显示。 |
| [当前仪表源码](firmware/) | **4.1.9-beta.4** | [Android 4.7.3（244）源码](https://github.com/sisi4376/BRZ-Garage/tree/b0139280c19a4f1631fd81b21a9ca52406893dee/android_app)、[鸿蒙 0.6.26（626）源码](https://github.com/sisi4376/BRZ-Garage/blob/b0139280c19a4f1631fd81b21a9ca52406893dee/harmony_app/README.md) | 新增可选的[胎压胎温试验页](#胎压胎温试验功能)，新装默认隐藏。公开安装包暂不包含此功能。 |

鸿蒙原生版暂无公开 HAP。Android 和鸿蒙可通过 v8 数据包迁移。向旧版 Android 4.6.8 迁移时请在鸿蒙端导出 v7 兼容包。

> [!WARNING]
> **BRZ Garage 现处于 Beta 公测阶段。烧录和调试仪表需要一定的动手与排障能力，AI 编程助手可以协助完成构建、烧录和问题定位。** 功能、界面、通信协议和本地数据结构仍可能调整；测试版本也可能出现兼容性问题、连接失败、程序异常或数据丢失。请在停车状态下完成配置与固件更新，并提前保留重要数据。仪表读数和推算结果仅供驾驶参考，不能替代原厂仪表或专业诊断设备。有软件开发经验的用户也欢迎协助改进本项目。
>
> 使用前请特别注意：
>
> ❗ **6MT** 根据转速和车速推算挡位。**6AT** 目前只测试基础数据，转速页不显示挡位。
>
> ❗ 目前仅 **ZD8 6MT** 完成实车适配。ZD8 6AT、ZC6 6MT / 6AT 和所有车型的胎压胎温读数仍待实车验证。
>
> ❗ 仪表断电后需由手机或 GNSS 重新授时，使用前请检查 TIME 状态；
>
> ❗ Android App 目前主要在 HarmonyOS 6 上测试，其他 Android 系统可能存在厂商兼容性差异；暂不支持 iOS；
>
> ❌ 本项目不能远程访问或控制车辆。GNSS 可用于授时和显示当前经纬度，仪表不提供轨迹或导航。如需为未来 GPS 扩展预留硬件，请选择 ESP32-S3-Touch-AMOLED-1.75-G（推荐）。
>
> ❌ 当前不建议外接锂电，也未采用保险盒常电供电方案，以避免额外的电气与蓄电池风险；
>
> ❌ 未及时同步到手机的行程会暂存在仪表的有限容量队列中，但不应将仪表视为完整的数据备份。
>
> ❗ **（谨慎使用该功能）** 多台手机可以轮流连接同一仪表，各自维护本地同步游标； 请勿让两台手机同时修改仪表设置或执行 OTA。
>
> 如果您愿意支持项目的开发和后续维护，可以[帮忙给作者的 Codex 花费回回血💰](https://afdian.com/a/4822y)

## 免责声明

BRZ Garage 是独立的社区开源项目，与 Subaru Corporation、上游项目作者及相关硬件厂商不存在官方隶属、授权或背书关系；相关名称与商标归各自权利人所有，详见 [版权与来源声明](NOTICE.md)。本项目目前处于 Beta 公测阶段，软件、固件、文档及相关工具均按“现状”提供，不承诺数据准确性、运行稳定性或对特定车辆、适配器和手机系统的兼容性。

仪表读数、挡位与油耗推算、续航估算及保养提示仅供参考，不能替代原厂仪表、车辆用户手册或专业检测，也不应作为驾驶、维修或安全决策的唯一依据。请在使用前核对车型、硬件与供电方案，并自行评估安装、接线、烧录、升级及第三方适配器可能带来的设备损坏、蓄电池亏电、车辆异常、数据丢失等风险，提前备份重要数据。安装不得遮挡视线或影响安全气囊与车辆操控；配置、调试和更新应在安全停车状态下完成，驾驶时请勿操作设备。

在适用法律允许的范围内，且除非另有书面约定，作者、贡献者及分发者不提供明示或默示担保，并按 [GPLv3 第 15—17 条](LICENSE) 限制因使用或无法使用本项目所产生的损失责任。本声明不排除或限制适用法律规定不得排除或限制的责任，也不改变 GPLv3 赋予用户的权利。

## 已知限制

- 转速表和车速表运行时仍可能出现轻微卡顿，高转速闪烁提醒目前仍在优化；
- 后台自动唤醒受不同手机厂商的系统策略限制。现版本已加入系统 LE 配对、伴生设备关联、系统 BLE 扫描、自检和前台服务，但仍无法保证所有系统都会自动拉起 App；
- HarmonyOS 系统自动唤醒功能目前存在缺陷，需要手动开启App；
- 授时桥只负责时钟兜底。若仪表仍未显示有效时间，请手动打开 App；行程可以继续保存，但开始和结束时间可能缺失。

## 这是什么？

**BRZ Garage** 是一款开源的 BRZ 车载仪表。ESP32-S3 通过低功耗蓝牙（BLE）连接 ELM327，在 1.75 英寸圆形 AMOLED 屏上显示转速、车速、温度和油耗。手机不在车上时，仪表也能独立采集数据、记录行程，等下次连接再同步。

配套的 **BRZ Garage App** 可以为仪表授时、选择车型、编排表盘、调整亮度和无线更新固件。行程、加油、保养、维修与日常花费都保存在手机本地。

想先看看圆屏效果，可以试试 [Windows 原生 LVGL 模拟器](simulator/README.md)。自行搭建仪表时，可查阅[硬件与支架](https://github.com/sisi4376/BRZ-Garage/blob/bcd17ba1dd2252b180b2cc7547d7c1166b155679/hardware/README.md)、[外设接线](docs/hardware/README.md)和[仪表与手机通信协议](PROTOCOL.md)。

<img src="https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/Concept_image_2.png" width="50%">

(概念图由AI生成)


<details>
<summary>架构图（点击查看详情）</summary>
    
```mermaid
flowchart LR
    subgraph CAR["🚗 车辆端"]
        OBD["🔌 OBD-II 接口"] --> ELM["📡 BLE ELM327"]
    end

    subgraph GAUGE["⭕ AMOLED 圆形仪表"]
        CORE["⚡ ESP32-S3 数据中心"]
        LIVE["🏎️ 实时驾驶<br/>转速 · 挡位 · 温度"]
        TRIP["🧭 行程统计<br/>里程 · 油耗 · 驾驶极值"]
        CORE --> LIVE
        CORE --> TRIP
    end

    subgraph PHONE["📱 BRZ Garage"]
        LINK["🔗 自动连接与授时"]
        REVIEW["📊 行程 · 加油 · 续航"]
        CONTROL["⚙️ 车型 · 亮度 · OTA"]
        LINK --> REVIEW
        LINK --> CONTROL
    end

    ELM ==>|"实时 OBD 数据"| CORE
    CORE <-->|"BLE 双向同步"| LINK
    GNSS["🛰️ GNSS（可选）"] -.->|"授时 · 经纬度"| CORE
    CONTROL -.->|"Wi-Fi 热点传输固件"| CORE
    CORE -.->|"手机断开也能保存"| NVS["🔒 仪表本地数据"]
    LINK -.->|"不上传云端"| DB["🗂️ 手机本地记录"]

    classDef car fill:#E8F3FF,stroke:#3B82F6,color:#0F172A
    classDef gauge fill:#FFF3CD,stroke:#F59E0B,color:#0F172A
    classDef phone fill:#E9FBEF,stroke:#22C55E,color:#0F172A
    classDef storage fill:#F3E8FF,stroke:#A855F7,color:#0F172A
    class OBD,ELM car
    class CORE,LIVE,TRIP gauge
    class LINK,REVIEW,CONTROL phone
    class NVS,DB storage
```

</details>

> [!IMPORTANT]
> **仪表连接 ELM327，BRZ Garage App 连接仪表。** 普通 BLE ELM327 通常只允许一个客户端，使用仪表时不要再让 Car Scanner 或 OBD Studio 同时直连同一个适配器。
>

## 为什么采用 ESP32 + ELM327？

- ✅ **手机无需常驻**：仪表可独立采集 OBD 数据，并暂存待同步行程；
- ✅ **扩展原车信息**：集中展示驾驶、温度、油耗和行程数据；
- ✅ **安装相对简单**：仪表与 BLE ELM327 配合使用，无需改动车辆 ECU。

## 先确认你的设备能用

| 项目 | 当前要求 | 支持状态 |
|---|---|---|
| 车辆 | Subaru BRZ ZD8 6MT | ✅ 已完成实车适配 |
| 车辆 | Subaru BRZ ZC6 6MT / 6AT、ZD8 6AT | 🧪 已接入，等待实车验证 |
| 仪表开发板 | Waveshare ESP32-S3-Touch-AMOLED-1.75-G（推荐）/ 1.75-B（兼容）/ 1.75（兼容）（**如需为未来 GPS 扩展预留硬件，请购买 1.75-G 版本**），466×466，16 MB Flash，8 MB PSRAM | ✅ 支持 |
| OBD 适配器 | 支持 BLE 的 ELM327 兼容设备 | ✅ 支持，品质会影响稳定性 |
| 手机 | Android 8.0 或更高版本 | ✅ 提供 APK，鸿蒙原生版另提供源码 |
| 其他车型、旧款 1.85 英寸 LCD | — | ❌ 当前用户版不支持 |

如果你的硬件或车型不在表中，请不要直接烧录。源码中保留的历史板型和其他车辆配置，不代表当前版本已经开放或验证。

## 仪表界面预览

| 挡位与转速 | 关键温度 | 油耗信息 |
|:---:|:---:|:---:|
| ![挡位与转速页面](docs/images/gauge-gear.png) | ![温度页面](docs/images/gauge-temp.png) | ![油耗页面](docs/images/gauge-fuel.png) |
| 转速提醒、挡位推算（仅为模拟示意，挡位关系有误） | 水温、进气温、机油温 | 瞬时、本次与累计油耗 |
| **行程总览** | **历史行程** | **转速提醒** |
| ![行程总览页面](docs/images/gauge-trip.png) | ![历史行程页面](docs/images/gauge-history.png) | ![高转速提醒页面](docs/images/gauge-rpm.png) |
| 里程、时间、累计燃油 | 本地保存，断点同步到手机 | 阈值与动画效果预览（实车闪烁提醒仍在优化） |
| **指针表盘** | **趋势图** | **胎压胎温（试验）** |
| ![水温指针表盘](docs/images/gauge-needle.png) | ![转速趋势图](docs/images/gauge-chart.png) | ![ZD8 四轮胎压与胎温](docs/images/gauge-tpms-zd8.png) |
| 可选择要观察的读数 | 回看最近约 30 秒的变化 | 4.1.9-beta.4 可选，轮位与读数待实车验证 |

> 上图由项目自己的 [LVGL 模拟器](simulator/README.md) 渲染，使用的页面代码和字体资源与固件相同。数值为演示数据。

## App 界面预览（部分展示）

| 车辆首页 | 当前驾驶 | 驾驶足迹 |
|:---:|:---:|:---:|
| ![BRZ Garage 车辆首页预览](https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/app-home-preview.jpg) | ![BRZ Garage 当前驾驶预览](https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/app-current-drive-preview.jpg) | ![BRZ Garage 驾驶足迹预览](https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/app-trips-preview.jpg) |
| 主页：里程与续航 | 主页：当前行程 | 历史行程 |

| 驾驶详情 | 全能记账 | 设置 |
|:---:|:---:|:---:|
| ![BRZ Garage 驾驶详情预览](https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/app-trip-detail-preview.jpg) | ![BRZ Garage 全能记账预览](https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/app-oil-preview.jpg) | ![BRZ Garage 设置页面预览](https://raw.githubusercontent.com/sisi4376/BRZ-Garage/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/images/app-settings-preview.jpg) |
| 历史行程详情 | 全能记账 | 车辆、仪表与 OTA 管理 |

> App 预览使用演示车辆与行程数据。不同版本的设置入口和实际布局有所差异，绑定步骤见[连接车辆](#3-连接车辆)。

## 功能全景

| 功能 | 你能获得什么 |
|---|---|
| 🏎️ **实时驾驶仪表** | 左右滑动即可查看转速、车速、水温、进气温、机油温、发动机负荷、节气门、电压和点火提前角。具体读数取决于车辆与适配器。BRZ 的机油压力读数需要另接传感器。 |
| 📈 **趋势图** | 每秒记录一次已有读数，保留最近约 30 秒的变化。切到其他表盘时仍会记录，切回来就能接着看。最新值在最右侧，缺失时段留空。 |
| 🛞 **胎压胎温（试验）** | 仪表源码 4.1.9-beta.4 可按轮位显示胎压和胎温，并从配套 App 同步车身俯视图。需要手动添加表盘，详见[启用方法与限制](#胎压胎温试验功能)。 |
| 🛰️ **GNSS 授时与 GPS 显示** | 1.75-G 可用板载模块，1.75 / 1.75-B 可[外接模块](docs/hardware/README.md)。三槽位任意一格或五槽位底格可选 GPS，经纬度同一行显示，保留两位小数。无模块、定位失效或超过 5 秒未更新时显示 `--`。 |
| 🚘 **3D 车辆** | 在 App 的「3D 车辆」中选择中规外观、车漆与外饰。ZD8 可选锋芒限量版或自选外观，ZC6 可选六种中规外观。左右滑动切换八个环绕视角，下滑进入顶视，双指张开查看轮毂、车牌或车顶细节。查看 3D 车辆无需升级仪表。Android 4.7.3 和鸿蒙 0.6.26 源码版还支持按车型保存默认角度。 |
| 🎯 **6MT 驾驶辅助** | 根据转速与车速推算挡位，暂时无法确认时留空。支持自定义转速提醒阈值，高转速闪烁动画仍在优化。 |
| 🌡️ **温度与状态监控** | 把水温、进气温和机油温集中在同一页面，也可使用指针或曲线页面观察指定数据的变化趋势。 |
| 🧭 **三种行程视角** | 同时记录“本次行程”“自上次加油”和“自定义行程”的里程、驾驶时间与耗油量；自定义基线同步到仪表后，手机断开也能继续统计。 |
| 🏁 **驾驶回顾** | 每次行程可查看平均时速、最高速度、最高转速、平均油耗、燃油消耗和分行显示的起止时间；行程支持本地修订和手动拆分，旧记录与缺失数据会明确标注。在配套源码版 App 中横向滑动驾驶日历时，星期固定在左侧。 |
| ⛽ **油量、续航与加油记录** | App 显示剩余油量和估算续航，首页在更新时间下方提示续航仅为估计结果。Android 4.7.3 源码版在续航右侧分两行显示油量百分比和估算升数。支持手动加油记录；仪表还能通过连续油位采样识别加油事件，识别阈值可在 **5～20 L** 间调节。 |
| 🔧 **保养与维修管理** | 根据项目养护表只追踪实际更换、添加和轮胎换位项目；一次保养可多选，App 会按当前里程推荐项目，也允许增加或移除额外项目。未有历史记录时，首次阈值从 **0 km** 起算。 |
| 📊 **用车记账统计** | 统一记录加油、保养和包含“维修”在内的日常花费；趋势图逐月显示近 12 个月金额，明细则从第一条记录连续展示至今，并提供日常小类别占比。Android 4.7.3 和鸿蒙 0.6.26 源码版新装默认使用精细版，依次显示资产、固定开销、加油、日常。点右上角切换版本，覆盖安装保留原选择。精细记账的月账本和年账本显示非固资净支出，下方列出当前持有资产的数目和登记价值。 |
| 🗓️ **清晰的月度归档** | 行程和各类账目按月份分隔，记账月份同时显示记录数量与小计，长时间使用后仍便于查找。 |
| 📱 **自动连接与后台同步** | 绑定后可由系统 BLE 唤醒 App，优先为仪表授时，再同步车辆快照和历史行程；驾驶时常驻通知会直接显示时长与已行驶里程。 |
| ⚙️ **仪表启动与等待通知** | 在「仪表设置 → 仪表页面设置」选中表盘，点「设置为默认启动页」。可选「版本与设置」或任意已添加的表盘。按充电口位置选择朝向，默认在右侧，同步后下次上电生效。Android 未连接仪表时，常驻卡片显示“停车中”和最近同步的里程与估算续航。可在「通知管理」分别设置年审、保险和保养提醒。 |
| 🎚️ **仪表页面设置** | 「版本与设置」固定为第 1 页，另可编排最多 **20 页**。三槽位、四槽位、五槽位信息页及指针、趋势图可重复添加并分别选数据，专用表盘每种限一页。手机可离线编辑、重排和预览，重新连接后自动同步。仪表的「版本与设置」页还会显示燃油余量，剩余 25% 或以下时以黄色提示。 |
| 🎬 **开机动画自定义** | 公测版和源码版均支持。在“仪表设置 → 开机动画自定义”导入不超过 10 秒的视频、GIF 或静态图片，预览圆屏效果后选择“应用到仪表”。手机可保留多份，仪表每次使用一份，也可恢复默认图片。导入时可完整显示、居中铺满、缩小留黑边或放大至 8 倍，拖动选取局部。已有素材可调整取景并另存，找回已裁掉的部分需重新导入原文件。播放时仪表在后台连接并采集数据。轻触屏幕可跳过，否则播完后显示仪表，起步和告警不会打断动画。请停车后再写入或恢复，操作期间将暂停采集并重启仪表。 |
| 🎛️ **手机端车辆管理** | 在 App 中切换 ZD8/ZC6、调整 10%～100% 日间亮度、校准车辆里程、控制首页卡片，并把设置发送到仪表后回读确认。设置入口随 App 版本变化，详见[连接车辆](#3-连接车辆)。 |
| ✨ **统一的新版界面** | 首页、驾驶足迹、记账、设置、详情页和弹窗采用统一的圆角卡片、状态主视觉与导航层级；App 恢复原有系统字体显示方式。 |
| 💬 **问题反馈** | 在公开版的「设置 → 应用 → 问题反馈」或源码版的「设置 → 问题反馈」中生成脱敏诊断摘要并打开 [GitHub Issues](https://github.com/sisi4376/BRZ-Garage/issues/new)；提交前可以检查和修改全部内容，也可复制反馈模板，不会自动上传车辆记录、账目或完整蓝牙地址。 |
| ©️ **知情同意与版权** | 首次使用先阅读安全、数据、权限、版权、GPLv3 与非官方声明；分别确认后才会申请系统权限和启动仪表连接，声明可在设置中复查或撤回。 |
| 🔄 **安全无线更新** | 独立固件页提供版本扫描、手动 OTA 与历史版本回滚；App 会检查板型、屏幕、Flash 和双 OTA 分区，并支持断点续传、SHA-256 校验和启动失败自动回滚。 |
| 🔒 **本地优先的数据设计** | 设置、累计统计和未同步行程保存在仪表，历史行程与用车账目保存在手机；日常功能不依赖账号或云服务。 |

## 准备清单

开始前请准备：

- Waveshare ESP32-S3-Touch-AMOLED-1.75-G（推荐，为未来 GPS／定位扩展预留硬件）、1.75-B（兼容）或 1.75（兼容）。
- 一条确认支持数据传输的 USB 线；
- BLE ELM327 兼容适配器；
- Android 8.0+ 手机；
- Windows 10 / 11 x64 电脑。使用一键烧录包无需安装开发环境，只有从源码构建时才需要 [ESP-IDF](https://docs.espressif.com/projects/esp-idf/en/v5.5.3/esp32s3/get-started/index.html)。

推荐购买链接（仪表尽量购买相同产品，ELM327 类似产品均可）：

- [Waveshare ESP32-S3-Touch-AMOLED-1.75 系列：1.75-G（推荐）、1.75-B（兼容）、1.75（兼容）](https://e.tb.cn/h.8xLQrmnxrSXpy9i?tk=vgfbTnGLVRA)
- [ELM327](https://e.tb.cn/h.8xL9TOFCOBy4qnl?tk=XBTFTnGKMOw)

## 第一次安装

### 1. 烧录仪表

#### Windows 一键烧录（免安装开发环境）

下载 [Windows x64 一键烧录包 r4 · 内置固件 4.1.8-beta.1](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-Flasher-v4.1.8-beta.1-r4-Windows-x64.zip)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-Flasher-v4.1.8-beta.1-r4-Windows-x64.zip.sha256)）。新板首次安装或有线恢复使用这个 ZIP。发布页单独提供的 `.bin` 仅用于 OTA，不能当作整片镜像烧录。

1. 将 ZIP **完整解压**，用 USB 数据线连接仪表。
2. 双击 `Start-Flasher.cmd`，等待自动识别 USB 串口并确认开发板型号。工具每 2 秒监测插拔、显示设备名称并排除蓝牙虚拟串口；多个 USB 候选设备需要手动选择。
3. 新板或原厂/其他固件勾选“首次安装”，已有 BRZ 仪表重装通常不用勾选。
4. 点击“开始烧录”，查看实时备份百分比、已读取容量和耗时，等待写入、校验与重启完成。写入时显示当前分区进度，不代表整次操作已完成。

支持 Windows 10/11 x64，无需安装 Python、ESP-IDF 或编译工具。工具先核验固件、检查 ESP32-S3 和 16 MB Flash，再完整备份原始 Flash；不执行整片擦除。同分区 BRZ 固件普通重装保留 NVS 数据和开机动画。具体开发板型号仍需人工确认，不能只凭芯片型号判断兼容。

在仪表的「版本与设置」页向下滑，轻触 USB 按钮可切换数据连接和仅供电模式，选择会保存。连接电脑烧录前请切回 `USB DATA: ON`。上电初期仍可能被车机短暂识别。[USB 使用说明](docs/USB_DATA_MODE.md)

备份和日志位于 `%LOCALAPPDATA%\BRZ-Garage\Flasher\backups\`，可在界面中直接打开。备份包含设备与行程数据，请妥善保存。维护者的打包命令及验证方式见 [烧录包说明](firmware/README.md)。

#### 从源码构建并烧录（开发者）

以下步骤烧录[当前仪表源码](https://github.com/sisi4376/BRZ-Garage/tree/BRZ-Garage-obd) **4.1.9-beta.4**。ESP-IDF 项目位于 `firmware/`，下方脚本从仓库根目录运行。只想编译和检查镜像时，可按[固件构建说明](firmware/README.md#从当前源码构建)操作，无需连接仪表。

建议使用 **ESP-IDF 5.5.3**。请按乐鑫官方的 [Windows 工具链安装说明](https://docs.espressif.com/projects/esp-idf/en/v5.5.3/esp32s3/get-started/windows-setup-scratch.html) 安装，完成后选择 **Run ESP-IDF PowerShell Environment**。已经安装过的用户可从开始菜单打开 **ESP-IDF PowerShell**。

先确认工具可用：

```powershell
idf.py --version
esptool.py version
```

用 USB 连接仪表，然后查看串口：

```powershell
[System.IO.Ports.SerialPort]::GetPortNames()
```

进入仪表源码的根目录，将示例路径和 `COM5` 换成你的实际目录和串口。

```powershell
Set-Location C:\path\to\BRZ-Garage-obd
.\tools\flash_gauge.ps1 -Port COM5 -Board AMOLED_175
```

脚本会检查板型、备份原有配置、编译当前固件并烧录。确认屏幕上的串口和板型无误后，按提示输入大写 `FLASH`。

> [!WARNING]
> 不要运行 `erase_flash` 或 `idf.py erase-flash`。整片擦除会删除 ELM327 配对、车型、主题、累计油耗和未同步行程。推荐脚本不会执行整片擦除。

烧录成功后，仪表会自动复位并显示启动画面。配置备份保存在 `backups/manual/`，确认设备正常前请勿删除。

<details>
<summary><b>一直停在 Connecting… 怎么办？</b></summary>

1. 关闭串口监视器、IDE 和其他可能占用串口的软件。
2. 按住开发板的 `BOOT` 键。
3. 短按并松开 `RESET/RST`。
4. 松开 `BOOT`。
5. 重新执行同一条烧录命令。

</details>

### 2. 安装 BRZ Garage

下载并安装 [BRZ Garage 4.7.2-cn.1 APK](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-v4.7.2-cn.1-debug.apk)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-Garage-v4.7.2-cn.1-debug.apk.sha256)）。刚用上面的 Windows 包烧录过，直接绑定即可。已有旧版单表可在绑定后[用 App 更新至 4.1.8-beta.1](#用-app-更新仪表固件)。

- 升级前先导出数据备份，再用同签名的 APK 覆盖安装，**不要先卸载旧版**。
- 首次启动先阅读并分别确认安全/数据与版权/许可声明；确认前 App 不会申请权限、连接仪表或启动后台服务；
- 授予“附近设备”、通知，以及 Android 13+ 的附近 Wi-Fi 权限；
- 如果系统提示未知来源安装，只应对从本仓库下载的 APK 临时授权；
- 华为/鸿蒙手机还需要允许自启动、关联启动和后台活动，并关闭电池优化。

> [!NOTE]
> 公开版按下方步骤手动选择车型。使用 Android 4.7.3 或鸿蒙 0.6.26 源码版时，首次确认声明后会进入「快速开始」，可提前保存车型并按提示开启权限。以后可从「设置 → APP设置 → 快速开始」重新打开。

### 3. 连接车辆

| 在 App 中操作 | 公测版（Android 4.7.2-cn.1 / 鸿蒙 0.6.25） | 源码版（Android 4.7.3 / 鸿蒙 0.6.26） |
|---|---|---|
| 绑定仪表 | 设置 → 车辆 → 我的仪表 | 设置 → 仪表设置 → 我的仪表 |
| 选择车型 | 设置 → 车辆 → 车型与车辆名称 | 设置 → 车辆设置 |
| 编排表盘 | 设置 → 应用 → 仪表设置 → 仪表页面设置 | 设置 → 仪表设置 → 仪表页面设置 |
| 更新固件 | 设置 → 应用 → 仪表固件更新 | 设置 → 仪表设置 → 仪表固件更新 |
| 备份和迁移 | 设置 → 应用 → 数据迁移 | 设置 → APP设置 → 数据迁移 |

1. 将 ELM327 插入车辆 OBD-II 接口，启动车辆，或让 ECU 保持可响应状态。
2. **在仪表上**左右滑到「版本与设置」页，向上滑进入 `BLE SCAN`，选择自己的 ELM327。仪表会记住选中的适配器，下次上电自动连接。
3. **在手机上**打开「我的仪表」，绑定名称以 `SkyGauge` 开头的仪表。Android 用户按系统提示确认伴生设备关联。
4. 按车身代际（ZD8 / ZC6）和变速箱（6MT / 6AT）选择车型，点「保存并同步车型」，等待仪表回读确认。已在「快速开始」保存车型的，绑定后核对同步结果即可。
5. 回到仪表页，确认 `OBD` 变绿，转速、车速和温度开始刷新。

> [!TIP]
> 未使用 GNSS 时，仪表断电后需要手机重新授时。Android 用户可在「设置 → 应用」（4.7.3 源码版为「设置 → APP设置」）打开「开机自启 / 自动连接」，再进入「系统级 BLE 唤醒」确认伴生关联有效。

## 日常使用

左右滑动切换表盘。在「版本与设置」页，上滑扫描 OBD 适配器，下滑进入仪表设置。驾驶时请不要操作触摸屏。

| 表盘顶部 | 🔴 红色 | 🟡 黄色 | 🟢 绿色 |
|---|---|---|---|
| `OBD` | 未连接适配器 | 已连接，等待读数或数据已过期 | 正在收到有效读数 |
| `TIME` | 本次上电尚未授时 | 已授时，手机已断开 | 已授时，手机已连接 |

### 胎压胎温（试验功能）

**公开版 4.7.2-cn.1 没有这个入口。** 试用时请将仪表固件 **4.1.9-beta.4** 与 Android 4.7.3 或鸿蒙 0.6.26 源码版配套使用。

1. 先核对仪表版本。如需升级，请在停车后进入「仪表设置 → 仪表固件更新」，按提示手动升级。
2. 在「仪表设置 → 仪表页面设置 → 添加页面」选择「胎压胎温」。新布局默认隐藏此页，每套布局限一页，可移动、移除或设为启动页。升级保留已保存的布局和启动页。
3. 在手机首页打开 3D 车辆预览，等待模型加载完成。手机会按车型、车漆、光泽和外饰生成车头朝上的俯视图，连接仪表后自动同步。仪表断开手机后仍显示上次同步的车图，首次同步前显示对应车型的蓝色默认图。

每个轮位上方显示胎压（kPa），下方显示胎温（°C）。仪表连接适配器后会在后台轮询，无需一直停留在此页。胎压和胎温分别更新，同类查询至少间隔 8 秒。缺失或 45 秒未更新的数值显示 `--`。适配器需支持相应的寻址与流控命令，实际支持情况、换算和轮位仍需实车核对。请以原车仪表和胎压计为准。

### 常用功能一览

- **实时数据**：转速、车速、水温、进气温、机油温、负荷、节气门、电压等；
- **驾驶辅助**：6MT 挡位推算、转速提醒和数据断开提示；
- **油耗与里程**：本次/累计油耗、行程里程、驾驶时间和估算里程；自动识别加油的历史卡片可显示当次加油时的估算里程；
- **行程回顾**：在 App 中查看历史行程的速度、转速、油耗和起止时间，必要时可修订或手动拆分，记录按月份清晰分隔；
- **保养管理**：按里程快捷勾选本次更换项目，一次保存多个项目，并保留手动增减能力；
- **用车记账**：记录加油、保养、维修和其他日常花费，查看近 12 个月趋势及从首条记录开始的完整月度明细；
- **车辆管理**：在 App 中切换 ZD8/ZC6、调整 10%～100% 日间亮度、校准车辆里程并记录加油；
- **本地数据**：仪表和 App 的记录保存在本机，不上传云端。

熄火后若仪表仍有供电，连续 **15 分钟**未恢复有效转速就会结束并保存行程，期间再次启动则继续记录。若仪表随车断电，行程先保留为待结算状态。下次上电并通过手机或 GNSS 取得有效时间后，仪表会根据间隔合并或归档行程，再与手机同步。因此，熄火后 App 不一定会立即显示刚结束的行程。

> [!NOTE]
> 覆盖安装新版 APK 会保留 App 本地记录；卸载 App 或清除应用数据会删除手机端的行程、加油、保养、维修和记账数据。仪表只保留有限的滚动历史与待同步队列，不能替代手机端数据备份。

## 用 App 更新仪表固件

App 使用内置镜像，日常升级无需单独下载 `.bin`。Android 4.7.2-cn.1 和鸿蒙 0.6.25 内置 **4.1.8-beta.1**，Android 4.7.3 和鸿蒙 0.6.26 内置 **4.1.9-beta.4**。

1. 停车，保持仪表稳定供电，先同步行程并导出数据备份。
2. 公开版打开「设置 → 应用 → 仪表固件更新」。源码版打开「设置 → 仪表设置 → 仪表固件更新」。
3. 点击「扫描是否需要更新」。扫描只读取设备信息，不会立即更新。核对当前版本和目标版本，版本相同无需重刷。
4. 按手机系统选择更新方式，完成驻车确认。
   - **Android** 通过兼容性检查后，点「手动进入 OTA 并更新」，按提示连接仪表的 Wi-Fi 热点。
   - **鸿蒙原生版** 点「选择最新固件」和「开启仪表更新热点」，在系统 Wi-Fi 设置中连接仪表热点，再回到 App 点「确认上传所选固件」。
5. 保持 App 在前台，等待传输、校验和自动重启。重新连接后核对仪表版本。

运行 **4.1.9-beta.4** 的仪表会在开启更新热点前保存行程，上传完成后再次检查。保存失败或超时会停止本次更新。首次从旧固件升级时，仍由旧固件负责保存。

如需回退，使用同一页面的“选择历史版本回滚”；回滚同样必须停车、保持稳定供电并完成风险确认。

更新时 App 会校验仪表型号、屏幕、Flash、双 OTA 分区和文件 SHA-256。传输短暂中断时会尝试断点续传；新固件无法正常启动时，引导程序会自动回滚。NVS 设置、累计统计、未同步行程和开机媒体不会被主动擦除。

使用 4.1.4-beta.6 仪表时，如果无线更新在约 75% 处重启，请先覆盖安装 Android 4.7.2-cn.1，再从固件页升级到内置的 4.1.8-beta.1。新版 App 会在续传时对齐旧仪表所需的分块边界。

> [!CAUTION]
> 固件检查和更新可能暂停 OBD 采集与行程记录。严禁在行驶中使用这些功能。

<!-- 暂时隐藏：常见问题

## 常见问题

| 现象 | 优先检查 |
|---|---|
| 找不到串口 | 更换确认支持数据的 USB 线；换 USB 口；重新插拔后比较端口列表 |
| 烧录卡在 `Connecting...` | 关闭占用串口的软件，并按上面的 BOOT/RESET 步骤进入下载模式 |
| 仪表找不到 ELM327 | 确认适配器是 BLE 而不是经典蓝牙/Wi-Fi；让车辆 ECU 保持唤醒 |
| App 找不到仪表 | 给 App“附近设备”权限；打开系统蓝牙；确认仪表已正常启动 |
| OBD 连接后没有数据 | 关闭其他直连 ELM327 的 App；重新上电；查看 [OBD 故障排查](docs/OBD_TROUBLESHOOTING.md) |
| App 无法自动重连 | 重新打开 App 一次；解除“强行停止”；允许自启动和后台活动 |
| 部分数据一直无效 | 低价 ELM327 可能缺少命令或刷新过慢；不同年款/市场 ECU 也可能存在差异 |

-->

## OBD Studio 采集与回放（可选）

日常使用仪表只需安装 BRZ Garage。想对照原始读数或回放行程时，可单独使用 OBD Studio。采集前请断开仪表和其他 App 与 ELM327 的连接，再用 OBD Studio 直连适配器。

已发布的 Windows 数据采集工具 [OBD Studio 1.9](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-v1.9.exe)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-v1.9.exe.sha256)） 与 [Android OBD Studio beta.17](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-Android-v1.0.0-beta.17.apk)（[SHA-256](https://github.com/sisi4376/BRZ-Garage/releases/download/v4.7.2-cn.1/BRZ-OBD-Studio-Android-v1.0.0-beta.17.apk.sha256)） 支持四车型 A/B 分组轮询、实时点火提前角、录制和回放。见[采集与回放说明](https://github.com/sisi4376/BRZ-Garage/blob/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/OBD_RECORDER.zh-CN.md)。

Android OBD Studio beta.17 新增[森林人 SK7 / SKE 全量探测](https://github.com/sisi4376/BRZ-Garage/blob/b0139280c19a4f1631fd81b21a9ca52406893dee/android_app/obd_studio/README.md#森林人全量探测)，可在采集页选择车型。

**Windows 1.9 / Android beta.17** 的“全量 PID + 多模块增强”先发现应答模块，逐项询问 `7E0` 的 `0100–01FF`（含位图未声明的项目），再读取诊断快照并探测 127 条增强候选。探测结束后按模块采集有效项目 **10 分钟**，Android 的 BRZ 一键任务随后按所选车型采集 5 分钟。多模块扩展尚待实车验证。

Android OBD Studio **beta.18 测试版**尚未公开发布。该版在 BRZ 一键采集第一段和手动全量模式中，自动补读 `7A2` 支持位图列出、固定清单未覆盖的项目。查看[补读范围与原始记录](https://github.com/sisi4376/BRZ-Garage/blob/b72c1e96e83149d7be9fb31920b621be562bf6f5/docs/OBD_RECORDER.zh-CN.md#7a2-位图补读)。

## 当前边界

- **仪表读数**　机油温度首个读数立即显示，之后取最近三次读数的中位数再校准，超过 15 秒无新读数显示 `--`。车速和转速的数字、圆弧和指针随最新读数直接更新，保留开机扫表。其他可配置数据的数字直接更新，指针保留动画。
- **油量与加油识别**　油量取最近三次有效读数的中位数，重连后从第三次读数开始显示。自动加油识别以近 3 分钟的平均油位为基准。升幅达到 3 L 时暂停更新基准，连续三次新读数达到设定的加油阈值即记录。首次确认后 180 秒内，油位继续升高只上调同一笔加油量。转速或车速有一项有效且非零才更新基准，两者均为零时仍可识别加油。
- ZD8 6MT 是目前唯一完成实车验证的车型；其余三款共用相同的 A/B 轮询。ZC6 用 Toyota Mode 21 读取 FA20 机油温度。两款 6AT 的转速页仅显示转速，挡位推断关闭。这三款仍待实车验证。
- 挡位、油耗、里程和加减速度是推算结果，只适合驾驶回顾，不能替代原厂仪表或专业诊断设备。
- 公测固件 4.1.8-beta.1 和当前源码 4.1.9-beta.4 均为单表模式（`STANDALONE`），不支持 MultiGauge 主从联动。
- 行程合并间隔固定为 15 分钟；旧 NVS 中的其他车型会归一为 ZD8。
- 1.75、1.75-B 和 1.75-G 共用同一套固件，设备清单统一显示 `Waveshare ESP32-S3-Touch-AMOLED-1.75-B`。App 仅在仪表上报的板型、屏幕、Flash 和双 OTA 分区等信息与固件清单匹配时允许更新。
- 本项目不是安全关键设备。不要把显示结果作为维修或驾驶安全决策的唯一依据。

<!-- 暂时隐藏：更多文档

## 更多文档

| 想了解的内容 | 文档 |
|---|---|
| OBD 无数据、断线或 PID 异常 | [OBD 故障排查](docs/OBD_TROUBLESHOOTING.md) |
| 车型选择和参数 | [车辆配置](docs/VEHICLE_CONFIG.md) |
| ZD8 协议与挡位策略 | [ZD8 协议指南](docs/BRZ_ZD8_PROTOCOL_GUIDE.md) · [挡位策略](docs/BRZ_ZD8_GEAR_STRATEGY.md) |
| 油耗如何计算 | [油耗计算说明](docs/FUEL_CALCULATION.md) |
| App 与行程同步 | [App 集成](protocol/INTEGRATION.md) · [行程 BLE 同步](protocol/TRIP_BLE_SYNC.md) |
| 不烧录预览界面 | [浏览器预览](simulator/preview/README.md) · [原生模拟器](simulator/README.md) |
| 主题制作 | [主题系统](docs/THEMING.md) · [主题模板](firmware/themes/README.md) |
| 完整版本历史 | [CHANGELOG](https://github.com/sisi4376/BRZ-Garage/blob/b72c1e96e83149d7be9fb31920b621be562bf6f5/CHANGELOG.md) |

开发者可从 [中文技术说明](https://github.com/sisi4376/BRZ-Garage/blob/bcd17ba1dd2252b180b2cc7547d7c1166b155679/docs/README.zh-CN.md) 或 [English README](https://github.com/sisi4376/BRZ-Garage/blob/bcd17ba1dd2252b180b2cc7547d7c1166b155679/docs/README.en.md) 开始了解目录结构、模拟器、车辆协议和移植细节。

-->

## 版权、致谢与许可

本项目基于 [steveEcode/obd_brz_gauge](https://github.com/steveEcode/obd_brz_gauge) 二次开发，该项目为本项目的仪表实现和硬件适配提供了重要基础与参考。

同时感谢 [zhaizhaitao/open_obd_dsp](https://github.com/zhaizhaitao/open_obd_dsp) 开源的原始仪表方案、[timurrrr/ft86](https://github.com/timurrrr/ft86) 整理的 FT86/BRZ CAN 资料，以及 [Hokori23](https://github.com/Hokori23) 提供的 NVS、页面刷新和 OBD 轮询性能建议。

本仓库当前采用 [GNU General Public License v3.0](LICENSE) 发布。允许使用、修改和分发；分发修改版本时必须继续按照 GPLv3 提供对应源代码。版权归属按组件区分：

```text
上游仪表代码：Copyright (C) 2024-2026 steveEcode and contributors
仪表修改部分：Copyright (C) 2026 sisi4376
Android App：Copyright (C) 2026 sisi4376
```

仪表固件由 sisi4376 于 2026 年在上游项目基础上修改，配套的 [BRZ Garage Android App](https://github.com/sisi4376/BRZ-Garage/tree/b0139280c19a4f1631fd81b21a9ca52406893dee/android_app) 为独立开发的手机端程序。原作者保留上游代码的版权。sisi4376 对自行完成的仪表修改和 Android App 代码分别主张版权。

第三方组件和素材继续适用其各自的许可证与版权声明。更完整的组件归属、内置固件说明和非官方声明请参阅 [NOTICE](NOTICE.md)。
