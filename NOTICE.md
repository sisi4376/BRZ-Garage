# BRZ Garage 版权与来源声明

## 1. 仪表固件

BRZ Garage 的仪表固件基于
[`steveEcode/obd_brz_gauge`](https://github.com/steveEcode/obd_brz_gauge)
修改开发。

```text
Copyright (C) 2024-2026 steveEcode and contributors
Modifications Copyright (C) 2026 sisi4376
```

上游作者保留其原始代码的版权。sisi4376 对 2026 年在本仓库中自行完成的修改和新增内容主张版权。仪表源码及其构建产物按照 GNU General Public License version 3（GPLv3）发布，完整条款见仓库根目录的 `LICENSE`。

## 2. Android App

BRZ Garage Android App 是本项目独立新增的手机端程序：

```text
Copyright (C) 2026 sisi4376
```

App 的版权声明与上游仪表代码的版权声明相互区分。按本仓库当前发布方案，App 代码同样按照 GPLv3 发布；这不表示上游作者参与了 App 的开发，也不表示 App 是上游项目发布的官方客户端。

## 3. App 内置仪表固件

以下文件是由本仓库中的定制仪表源码编译生成并随 App 打包的 OTA 固件：

```text
android_app/app/src/main/assets/firmware/obd_brz_gauge.bin
```

该文件不是从上游项目或其他第三方发布渠道下载的现成程序。它由 BRZ Garage 项目维护，用于匹配硬件的离线 OTA 更新；它不代表上游作者发布、审核、担保或认可的官方固件。

将该固件作为独立二进制文件随 APK 分发，不改变它自身及其对应源码适用的 GPLv3 条款。对应源代码、构建配置和修改记录均随本仓库提供。

历史回滚目录中的仪表固件亦按相同原则处理。

## 4. 第三方内容

胎压胎温的候选地址、轮位及换算参考 [OBDb / Subaru-BRZ 的信号定义](https://github.com/OBDb/Subaru-BRZ/blob/main/signalsets/v3/default.json)，测试使用该项目的 [2013 款](https://github.com/OBDb/Subaru-BRZ/tree/main/tests/test_cases/2013/commands)和 [2024 款回包样本](https://github.com/OBDb/Subaru-BRZ/tree/main/tests/test_cases/2024/commands)。衍生信号定义转换为四轮显示顺序、kPa 和 °C，按 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) 许可使用。

仪表胎压胎温页的俯视车身由 [Mona x Supercars](https://sketchfab.com/Car2022) 的 [Subaru BRZ (ZC6)](https://sketchfab.com/3d-models/subaru-brz-zc6-321a9ece66bb4616872892c01d279542) 和 [Subaru BRZ (ZD8)](https://sketchfab.com/3d-models/subaru-brz-zd8-2e8aca0407ae44d2802bc34761054a69) 模型重新着色、正交渲染并转换为索引色，沿用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 许可。

README 头图中的车尾基于 [GT Cars: Hyperspeed](https://sketchfab.com/Car2022) 的 [Subaru BRZ (ZD8)](https://sketchfab.com/3d-models/subaru-brz-zd8-2e8aca0407ae44d2802bc34761054a69) 模型重新渲染，尾灯轮廓经过简化。原模型采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 许可。

本仓库所含第三方库、组件、字体、图片或其他素材，其版权仍归各自权利人所有，并按各自许可证使用。目录中存在单独 `LICENSE`、`NOTICE` 或 `SOURCE` 文件时，以这些文件中的声明为准。

此前试用版本内置的 `BRZ UI Sans` 是 Noto Sans SC Variable 的裁剪版本，自 App 3.12.3 起不再包含在安装包中。历史字体的版权归 Adobe 等 Noto CJK 贡献者所有，按 SIL Open Font License 1.1 使用；来源、版本、校验值和许可证说明保留于 `android_app/third_party/fonts/brz_ui_sans/README.md`。

## 5. 非官方声明

BRZ Garage 是独立的社区项目，与 Subaru Corporation、上游项目作者及相关硬件厂商不存在官方隶属、授权或背书关系。产品名称和商标仅用于说明兼容对象，其权利归相应权利人所有。
