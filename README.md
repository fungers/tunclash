# FhClash · mihomo 透明代理

[![CI](https://github.com/fungers/tunclash/actions/workflows/ci.yml/badge.svg)](https://github.com/fungers/tunclash/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/fungers/tunclash)](https://github.com/fungers/tunclash/releases)
![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84)
![License](https://img.shields.io/badge/license-MIT-blue)

> 基于上游 [De4869/tunclash](https://github.com/De4869/tunclash) 持续定制与优化，完整保留原项目 **MIT License** 开源协议。

面向 **已 Root 的安卓手机**（KernelSU / Magisk / APatch / SukiSU）的 mihomo 透明代理方案：
**原生 Compose App + mihomo（Clash.Meta）内核 + Root 级 TUN 透明接管**，不占用系统 VPN 槽位，状态栏不出现 VPN 图标，也不会被常规检测 VPN 的应用识别。

---

## 1. 核心特性

| 能力 | 说明 |
|---|---|
| **mihomo 内核** | 随构建拉取最新 arm64 release（当前 v1.19.x），支持 VLESS / VMess / Trojan / Shadowsocks / Hysteria2 / TUIC / AnyTLS / WireGuard 等全部主流协议，支持 App 内一键升级与失败自动回滚 |
| **无 VPN 槽位** | 通过 `/dev/net/tun` + 策略路由接管流量，不创建 VpnService，不显示 VPN 图标 |
| **离线节点与按需真测速** | 关闭代理时照样完整展示节点与策略组（含 `proxy-providers` 扩展节点）；关代理点测速时按需在隔离端口拉起**无 TUN 纯测速引擎**（不建网卡、不改路由、不影响上网与热点），测完闲置 30 秒或切后台自动退出，零后台残留 |
| **切订阅 / 切节点秒响应** | 切换订阅立即刷新节点列表无需苦等；切换节点与出站模式秒更新界面并主动断开旧长连接（HTTP/2、QUIC），离线选节点开代理自动同步生效 |
| **分应用代理（支持多开/分身）** | 支持「仅选中走代理（白名单） / 仅选中直连（黑名单） / 全部应用」；通过 Root 扫描全系统多用户空间，支持双开 / 三开 / 四开应用独立勾选；列表按需代理程度智能排序；白名单模式自动使用 `gvisor` 栈，未勾选应用与热点完全直连不进内核 |
| **热点兼容与切网自愈** | 自动识别并动态放行手机热点子网（`pref 8990` 去程/回程双放行），开热点稳定直连；后台 `netwatch` 监测 Wi-Fi / 蜂窝切换秒级重绑物理网卡，严格排除 VoLTE/IMS 受限网卡，杜绝久用切网断网 |
| **首页一体化与双列节点** | 首页合并实时公网 IP、归属地、运行状态与大启停开关，独立「出站」卡片一键切规则 / 全局 / 直连并直达分应用设置；节点页双列网格布局；底部采用 FlClash 风格可拖动镜片导航栏 |
| **订阅导入与配置编辑** | 支持 Clash 订阅链接（自动识别 YAML / base64 分享链接）、多行节点链接、本地 YAML；支持内置全屏查看原始/生效配置、在线编辑校验与热重载，以及跳过自签名证书校验 |
| **自动选优与平台检测** | 并发测试叶子节点真实延迟（可随时取消、实时进度）并自动选出最快节点；一键检测 Google / YouTube / ChatGPT / GitHub / Netflix / Telegram / X / Spotify / Instagram / 百度可用性 |
| **在线广告规则** | 内置 `GEOSITE,category-ads-all` 并支持自定义 mihomo `rule-provider`（含常见预设），支持手动更新、条数统计与定时刷新 |
| **场景策略** | 按 Wi-Fi 名称（SSID）自动切换模式：黑名单命中走直连、白名单命中走代理；非 Wi-Fi 可单独配置规则 / 全局 / 直连 |
| **自动化** | 设置内开启「允许外部控制」后，支持 `tunclash://start/stop/pause/resume/switch?mode=` 深链与 `am broadcast -a com.mihomo.tproxy.action.AUTOMATION` 广播，方便 Tasker / MacroDroid 联动（默认关闭） |
| **连接管理** | 查看实时活跃连接、匹配规则、进程与包名，支持按应用筛选、单条/全部断开，并可一键加入代理名单或自定义规则 |
| **规则中心** | 查看当前生效规则与来源，支持添加/置顶/置底/删除自定义规则，保存前自动经 `mihomo -t` 校验并热重载 |
| **业务分流** | 内置 GEOSITE 业务组（AI / 流媒体 / Telegram / 游戏 / Apple / Microsoft）与智能分流，Play 下载 CDN 自动跟代理不卡等待 |
| **外观与快捷方式** | 跟随系统 / 深色 / 浅色三档，采用纯净品牌蓝 `#3568F0` 与冷白 / 深炭黑标准配色（无动态取色）；蓝白 `F.` 矢量图标；下拉通知栏「FhClash」快捷磁贴一键启停 |
| **开机自启与模块化** | 写入 `/data/adb/service.d/99-mihomo-tproxy.sh`，等待默认路由就绪后拉起并最多重试 3 次；可选刷入 KernelSU / Magisk 模块，自带独立 WebUI |
| **日志、诊断与免责声明** | 实时内核日志流（级别筛选 / 搜索 / 复制）、一键诊断报告、应用内检查 GitHub 新版本更新、设置页内置免责声明 |

---

## 2. 界面预览

<p align="center">
  <img src="docs/img/home.png" width="300" alt="首页：状态 / 流量 / 节点 / 模式 / 快捷操作">
  <img src="docs/img/logs.png" width="300" alt="日志：级别筛选 / 搜索 / 复制">
  <img src="docs/img/platform-test.png" width="300" alt="平台检测">
  <img src="docs/img/webui.png" width="300" alt="模块 WebUI（不装 App 也能用）">
</p>

> 截图仅作功能示意，节点名称已打码且不包含订阅地址。

---

## 3. 项目结构

```text
tunclash/
├─ Android/       FhClash 安卓客户端源码（Kotlin + Jetpack Compose）
├─ module/        KernelSU / Magisk 模块（含 ctl.sh 与独立 WebUI）
├─ scripts/       fetch-deps.sh（拉取内核与 geo 数据）、check-docs.sh（文档校验）
├─ docs/          演示截图与文档资源
└─ .github/       CI 校验与 Release 正式签名发布工作流
```

---

## 4. 安装与使用

### 4.1 下载

前往 [Releases](https://github.com/fungers/tunclash/releases) 下载最新版本：

| 文件 | 说明 |
|---|---|
| `FhClash-vX.Y.Z.apk` | FhClash 客户端（推荐，内置内核并自动安装） |
| `FhClash-Module-vX.Y.Z.zip` | KernelSU / Magisk 模块（可选，支持脱离 App 用 WebUI 控制） |

### 4.2 仅安装 App（推荐）

```bash
adb install -r FhClash-v1.8.6.apk
```

1. 打开 **FhClash**，在 KernelSU / Magisk 弹窗中授予 Root 权限（建议记住授权）。
2. 首次启动会自动把 mihomo 内核、geo 数据库和控制脚本部署到 `/data/adb/mihomo_tproxy`。
3. 切换到「订阅」页 → 点击右上角 **+** → 粘贴订阅链接或分享链接导入。
4. 切到「节点」页直接预览或测速挑好节点，回到「首页」点击右侧大开关即可启用代理。

### 4.3 刷入模块（可选）

```bash
adb push FhClash-Module-v1.8.6.zip /data/local/tmp/
adb shell su -c "ksud module install /data/local/tmp/FhClash-Module-v1.8.6.zip"
```

模块与 App 共用 `/data/adb/mihomo_tproxy` 目录，状态互通；安装模块不会覆盖已手动升级的新版内核。

---

## 5. 常用要点

- **主开关与实时 IP 卡片**：首页顶部卡片同时展示公网出口 IP、归属地、运营商、运行时长与代理状态，右侧圆形大按钮一键启停代理。
- **出站与分应用代理**：首页「出站」卡片可随时切换「规则 / 全局 / 直连」，右上角胶囊直接进入分应用设置；选择「仅选中走代理」后，未勾选应用与手机热点完全走原生网络。
- **离线看节点与测速**：代理关闭时也能浏览完整节点列表、点击单节点或整组测速、提前选好目标节点；测速结束后自动释放临时测速引擎，不留后台进程。
- **IPv6 处理**：默认关闭 IPv6 代理时，TUN 保持双栈但在内核规则层拒绝应用 IPv6（`IP-CIDR6,::/0,REJECT`），不在系统层全局封锁，避免影响运营商 VoLTE / IMS 通话与短信。
- **场景策略与自动化**：设置页可按 Wi-Fi SSID 自动切模式；如需配合 Tasker / MacroDroid 控制，请在设置中手动开启「允许外部控制」。
- **连接管理与规则中心**：在活跃连接页可按应用过滤连接并一键把应用/域名加进规则；右上角进入「规则中心」管理全部自定义规则。

---

## 6. 技术架构

```text
FhClash App（普通 UID） ──su──▶ Root 运行时 (/data/adb/mihomo_tproxy)
                                         │
                 ┌───────────────────────┴───────────────────────┐
                 │ 正式代理模式 (:9090)                           │ 离线测速模式 (:19090，按需启停)
                 │ • TUN 网卡 mihomo0（mixed / 白名单 gvisor）    │ • tun.enable: false（零网卡/零路由）
                 │ • auto-route → table 2022 + pref 8990 热点放行  │ • store-selected: false（不锁缓存）
                 │ • dns-hijack any:53 → fake-ip 198.18.0.0/16   │ • 测完闲置 30s 或退后台自动退出
                 │ • netwatch 监控物理网卡并过滤 VoLTE/IMS PDN     │
                 └───────────────────────┬───────────────────────┘
                                         │ 规则 / 分应用 UID / 节点出站
                                   代理节点 / DIRECT
```

---

## 7. 本地构建

依赖 JDK 17 / 21、Android SDK（`compileSdk 36` / `build-tools 36.1.0`）：

```bash
bash scripts/fetch-deps.sh                     # 下载 mihomo 内核与 geo 数据库
cd Android && ./gradlew testDebugUnitTest      # 运行单元测试
./gradlew assembleDebug                        # 编译 Debug APK
```

---

## 8. 常见问题

**Q：关闭代理后节点页测速会不会偷跑流量或费电？**
不会。平时关代理时后台没有任何内核进程；仅在你点击测速时按需启动一个无 TUN 的轻量测速内核，只发测速探测包，不接管手机任何应用流量，测完闲置 30 秒或切换后台即自动关闭。

**Q：开启「仅选中走代理（白名单）」后，开热点会受影响吗？**
不会。白名单模式下未勾选应用、系统热点服务（UID 1052/1073）以及热点转发子网（`pref 8990`）全部绕过 TUN，连接热点的设备完全走手机原生网络。

**Q：和其它 VPN / 代理 App 冲突吗？**
本方案虽不占用系统 VPN 槽位，但其它 VPN 开启后会接管系统路由表，使用前请先关闭其它代理或 VPN 应用。

**Q：怎么彻底卸载？**
先在 App「设置 → 停止内核」，再以 Root 清理运行时目录与开机脚本，最后卸载 App：

```bash
adb shell su -c "rm -rf /data/adb/mihomo_tproxy /data/adb/service.d/99-mihomo-tproxy.sh"
```

---

## 9. 不装 App 也能用：模块 + WebUI

刷入模块后，可在 KernelSU / Magisk 管理器中点击模块卡片的 WebUI 入口直接操作（支持概览、节点切换、测速、订阅与日志）；如需聚合多订阅、可视化分应用多开白名单、场景策略、规则中心与连接管理，推荐配合 FhClash App 使用。

---

## 10. 开源协议与致谢

本项目采用 [MIT License](LICENSE) 开源，感谢以下开源项目与贡献者：

- **[De4869/tunclash](https://github.com/De4869/tunclash)** —— 上游基础项目与核心架构来源
- **[mihomo / Clash.Meta](https://github.com/MetaCubeX/mihomo)** —— 核心透明代理内核
- **[meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat)** —— `geoip.metadb` 与 `geosite.dat` 规则数据
- **[FlClash](https://github.com/chen08209/FlClash)** —— 底部滑动导航栏与首页卡片交互灵感
- **[MagicNet](https://github.com/LIghtJUNction/MagicNet)** / **[NetProxy-Magisk](https://github.com/Fanju6/NetProxy-Magisk)** —— Root 级无 VPN 槽位透明代理早期思路参考
- **[KernelSU](https://github.com/tiann/KernelSU)** / **[SukiSU Ultra](https://github.com/SukiSU-Ultra/SukiSU-Ultra)** / **[Magisk](https://github.com/topjohnwu/Magisk)** —— 模块与 Root 运行环境
- **[Jetpack Compose](https://developer.android.com/jetpack/compose)** —— 原生安卓界面框架
