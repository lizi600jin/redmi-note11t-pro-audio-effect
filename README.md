# Redmi Note 11T Pro 扬声器音效 v1.1

![Redmi Note 11T Pro 扬声器音效 v1.1](docs/promo-banner.png)

专为 **Redmi Note 11T Pro / Pro+（`xaga`）** 打造的 KernelSU / APatch / Magisk 全局双扬声学精校与杜比增强模块。**系统级常驻免后台**，仅对内置双扬声器生效，插蓝牙 / USB / 3.5 mm 耳机与通话自动避让，完整刷机包约 `230 KB`。

> 适用环境：Redmi Note 11T Pro（`xaga`）· HyperOS / MIUI（Android 14）· KernelSU / APatch / Magisk

## 核心特性

- **1.5 ms 原生时域 DSP 引擎**：自研 `arm64-v8a` HIDL 级 `libspkeq.so` 原生 IIR 滤波器引擎，原地差分热更新零爆音，兼顾听歌高解析与游戏超低延迟（异常时自动无缝回退 `DynamicsProcessing`）。
- **杜比原厂外放满血增强**：无损挂载增强版 `dax-default-enhanced.xml` 外放基线（不改 `/vendor` 分区），解锁更充分的杜比外放动态与人声清晰度，同时完整保留原厂扬声器安全限幅，蓝牙与耳机链路完全零干扰。
- **1012H / 1216 双扬独立校准 + 竖屏 0° 实测精校**：针对顶部 `1012H` 与底部 `1216` 非对称双扬分别补偿，横屏自动镜像声道；v1.1 新增竖屏 0° 真机声学实测精校，4 kHz 凹陷回升 `+2.63 dB`，中低频补厚 `+1.1 ~ +2.3 dB`，上下扬声器全频总能量平衡至 `−0.48 dB`。
- **ISO-226 音量自适应保护（`volAdapt`）**：小音量自动补厚，14/15 高音量实测自动对 `160–250 Hz` 衰减 `2.1 ~ 3.7 dB` 防止振膜打底、对 `8–10 kHz` 柔化 `0.7 ~ 1.2 dB` 防止刺耳，全程零削波。
- **HyperOS 通知栏状态常驻**：定制纯白透明杜比双 D 状态栏图标与午夜蓝应用角标，静默低优先级通道不打扰，内置 Scene 同款防划走自动拉起守护（可在 WebUI 一键开关）。
- **内置图形调音台（WebUI）**：中性灰明暗双主题、顶栏一键原厂 A/B 对比、原厂杜比 DAP 曲线对照、全频 `20 Hz – 20 kHz` 参数均衡器（PEQ）+ 12 段推子 + AutoEQ / APO 导入导出 + 最多 16 组自定义命名槽位。
- **应用专属音效 + 杜比全景声实时总控**：支持中文应用名 / 包名搜索绑定独立预设或「原厂直出」；WebUI 内可直接实时调节杜比 DAX3 开关、场景模式、对白增强与音量平衡器。

## 真机实测频响与预设

![实测频响与竖屏新校准曲线](docs/eq-curve.png)

基于 Redmi Note 11T Pro 真机 0° 竖屏定点 48 kHz 粉噪实测（Welch 4096-pt 1/3 倍频程，相对原厂杜比外放 `Stock = 0 dB`）：

| 预设 ID | 名称 | 300–8k 净提升 | 听感特点与适用场景 |
|---|---|---|---|
| `dolby_plus` | **杜比声场精校**（默认·竖屏新校准） | `+5.35 dB` | 三频均衡通透，4 kHz 过渡顺滑、上下扬声场居中，日常主力推荐 |
| `balanced` | **均衡自然** | `+4.50 dB` | 增益克制自然，耐听监听取向，适合杂食音乐与长时间外放 |
| `vocal` | **清澈人声** | `+6.95 dB` | `1.6–2.5 kHz` 精准推高 `+10 dB+`，收住低频与极高频，适合播客 / 刷视频 / 网课 |
| `bass` | **澎湃低音** | `+3.23 dB` | `200 Hz` 额外推力近 `+10 dB` 并柔化高频，低频暖厚有氛围 |
| `punch` | **高能饱满** | `+5.78 dB` | 低频与 `10–16 kHz` 两端齐升，V 型动感外放，适合电音 / 电影 / 游戏 |
| `slot:s<N>` | **自定义多槽位** | 自定义 | 最多 16 组命名槽位，全频 PEQ / 12 段推子自由调音 |

## 安装与使用

1. 前往 [Releases](https://github.com/lizi600jin/redmi-note11t-pro-audio-effect/releases) 下载 `xaga-spk-eq-v1.1.zip`。
2. 在 KernelSU / APatch / Magisk 中本地刷入并**重启手机**（首次启用「杜比原厂外放满血增强」需重启挂载配置）。
3. 在管理器模块页点击 **「打开」** 进入 WebUI 调音台，点击 **「执行」** 可一键开关对比原厂外放。

**命令行控制**（修改后 1 秒内无爆音生效）：

```bash
SPKEQ=/data/adb/modules/xaga_spk_eq/bin/spkeq
su -c "$SPKEQ status"               # 查看实时引擎、杜比与遥测状态
su -c "$SPKEQ preset dolby_plus"    # 切换预设: dolby_plus / balanced / vocal / bass / punch
su -c "$SPKEQ set drive 2"          # 软推力档位: 0 / 1 / 2
su -c "$SPKEQ master off"           # 临时切回原厂对比（master on 恢复）
su -c "$SPKEQ toggle"               # 一键总开关
```

## 配置文件目录

```text
/data/adb/xaga-spk-eq/
├── engine.conf      主配置（预设 / 推力 / 自适应 / 通知栏常驻 / 杜比增强 / 微调）
├── slots/           自定义命名槽位（index + s1.conf, s2.conf, ...）
├── app_rules.conf   应用专属音效规则表
├── apps_cache.json  本机桌面应用中文名缓存
├── status.json      实时遥测与双扬曲线快照
└── service.log      运行日志（自动轮转）
```

## 卸载与编译

- **卸载**：在管理器中移除模块并重启，自动恢复原厂杜比配置并清理运行状态。
- **源码编译**（需配置 Android NDK + Android SDK `android.jar` 与 `build-tools/d8`）：

```bash
./build.sh
```

## 免责声明与许可

本模块通过系统挂载方式优化外放链路，不直接修改 `/vendor` 分区且保留原厂限幅保护；但修改系统音频框架仍存在一定风险，请在具备基础救砖与排查能力的前提下使用。作者不对任何设备损坏负责。

[MIT License](LICENSE) © 2026 600斤的立子
