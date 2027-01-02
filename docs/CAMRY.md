# DiPlay 凯美瑞 A 导航版

本分支以 DiPlay 0.2.23 为基础，适配八代凯美瑞先锋 A 导航车机。沿用应用 ID `com.gtmc.app.fengyunyx.b819`。这个包名也用于原车丰云悦享，安装前应确认车机当前包名、版本和签名。更新已有凯美瑞版需要相同签名和更高的 versionCode。

## 模块与边界

| 模块 | 责任 |
| --- | --- |
| `mobile` | Android 6 起的 ARM 应用、版本、签名和认证资产打包 |
| `common` | 设置与启动、投屏生命周期、诊断、更新状态和用户确认安装 |
| `shared` | 通用 CarPlay、iAP2、USB、网络和媒体会话，按当前连接选择车机适配 |
| `pioneer-adapter` | 先锋车型判断、系统服务、原生传输和车机能力 |
| `pioneer-ceam-stubs` | 编译期车机 API 声明 |
| `update-service` | Cloudflare 上的 OTA 接口、版本检查和 KV 下载 |

车型模式由 `CamryAdaptation` 管理。设置中可选择自动识别、强制开启或关闭。切换后重新连接以应用新的会话配置。车机模式下 USB 充电默认 1.5 A，画面宽度默认 250 mm。已保存的用户选择优先。原车应用管理由车主手动操作，启动不自动停用电子手册。

- [无线启动与热点](PIONEER_WIRELESS_STARTUP.md)
- [方向盘按键](PIONEER_STEERING_WHEEL.md)、[播放保护](PIONEER_PLAYBACK_PROTECTION.md)、[麦克风](MICROPHONE_PACKET_BUDGET.md)
- [导航 HUD](PIONEER_NAVIGATION_HUD.md)、[车速](PIONEER_VEHICLE_SPEED.md)

## 版本与升级

版本采用 `上游版本-camry-v适配序号`，其中 `camry` 的首字母大小写均可。例如 `0.2.23-camry-v1` 表示基于 DiPlay 0.2.23 的首次凯美瑞适配发布，同一上游版本的下一版为 `0.2.23-Camry-v2`，升级上游后可从 `v1` 重新开始。升级流程保留版本名中的大小写。只发布 stable 一个升级渠道。

在 `gradle.properties` 中维护 `diplayBaseVersion`。`mobile/build.gradle.kts` 根据上游版本和适配序号计算 Android `versionCode`。次版本和修订版本各占两位，适配序号为 1 至 99。安装包和更新清单使用同一版本名，发布流程核对 APK 和 Gradle 的输出，并检查已发布版本的编号。

## 构建与发布

见 [构建环境](BUILD.md) 和 [OTA 部署](CAMRY_SELF_HOSTING.md)。普通调试构建默认不打包认证资料，方向盘使用先锋系统按键服务。

```sh
./gradlew :pioneer-adapter:testDebugUnitTest :common:testDebugUnitTest --tests '*Camry*Key*' :mobile:assembleDebug
```

正式构建显式使用 `-PdiplaySourceOnly=false`，由发布环境提供授权的认证资料、签名和更新域名。请勿提交这些文件。未配置的更新域名为 `https://diplay.invalid`，不会访问原项目的更新服务。

车机通过 `POST /api/v2/apps/diplay/android/stable/check` 检查更新。客户端按 versionCode 比较版本，下载前再次查询发布状态，校验 SHA-256 后由用户启动安装。未部署检查接口时不会回退到无安全检查的旧清单。

公开下载页使用上游 `site/` 的 fork，和 OTA 接口一起由 Cloudflare Pages 托管。本次迁移未引入桌面安装助手、原车应用替换包或研发探针项目。

## 实车验收

### 已移植的辅助功能

- **方向盘逐键开关**：设置页可分别接管上一曲、下一曲、Mode、电话和语音键；关闭的键交还原车。Mode 键发送播放/暂停，电话键短按接听、长按挂断。CarPlay 会话切换后旧按键不会作用于新会话。
- **仪表歌曲信息**：设置页新增“仪表媒体”卡片，可关闭 CarPlay 歌曲信息，或选择“一直显示歌曲信息”以定时刷新原厂仪表。本期只包含基础 CEAM 文本与 IMeter 通路，未启用需要 root 的 0152 仪表增强补丁。
- **禁用爱趣听**：车机应用管理新增“禁用爱趣听”，与原有车机音乐播放保护相互独立；禁用后本机爱趣听及其语音功能不可用，手机音乐不受影响。
- **丰云悦享桌面卡片**：可分别关闭“表情和祝福语”和“CarPlay 状态（连接、导航目的地、剩余距离）”。卡片写入依赖原车 `jp.pioneer.ceam.home` 桌面、Usage Access 和 Android 7.1 及以下；关闭两项后后台卡片服务停止。DiPlay 自己的桌面小部件不受影响。

### 单应用启动与音频边界

- 冷启动使用系统开机广播。快速启动及先锋休眠恢复只由系统广播触发，沿用“车机启动后打开”。“打开 DiPlay 时连接”单独控制是否连接。不开启原车微信入口，也不要求安装启动助手。保留已在进行的连接，合并重复唤醒，挂起后取消旧的延迟启动。已打开的首页可重新发起连接，设置页和首次确认页不被自动跳过。
- 原仓库探针记录的先锋广播需要实车确认。验证同一轮的开机、USB、快速启动和恢复信号只打开一次，重复熄火后能再次唤醒。没有系统广播时，已选 iPhone 蓝牙重连及 USB 接入仍按各自设置工作。
- `key_manager` 在注册成功后接管切歌，断线时允许 Android 媒体键接管。长按 Siri 请求按会话和按压去重，通话期间拒绝。保留原厂应用，电子手册由用户手动管理。
- 仅在原车爱趣听确实响应暂停、CarPlay 音源仍选中且手机仍在播时，才允许重新申请音乐焦点。通话、麦克风、Siri、导航和提示音优先。恢复焦点不触发播放，用户暂停和会话切换取消待处理的恢复。

在车辆停稳时验证冷启动和休眠恢复、有线断开重连、无线蓝牙配对及热点切换。再逐项验证方向盘短按和长按、通话回声与音源恢复、HUD 导航退出、日夜切换。用测试版本验证同签名升级、校验失败、取消安装和旧版本缓存清理。模拟器和主机测试无法证明原车固件行为。
