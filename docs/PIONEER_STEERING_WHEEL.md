# 先锋方向盘输入

凯美瑞 A 导航适配开启且 CarPlay 会话有效时，DiPlay 向先锋系统服务 `key_manager` 注册监听。方控与播放保护、原车麦克风和仪表显示独立。普通调试版和正式版共用该实现，无需第三方车机 SDK。

## 输入和手势

`pioneer-adapter` 负责系统服务、键码与注册生命周期。`DiPlayVehicleIntegration` 将直连事件、前台窗口、Android 媒体会话和无障碍服务的事件交给相应的手势识别器。发送前和执行时校验原 CarPlay 会话。

| 先锋键码 | 处理 |
| --- | --- |
| 554 下一曲、555 上一曲 | 消费按下和松开。与按下配对的短按松开只切一首，长按、取消、通话期间不切歌。 |
| 570 语音 | 在“方向盘 Siri 按键”和“仅长按打开 Siri”开启且双击关闭时处理。按下和短按放行，确认长按且 Siri 请求入队后消费后续重复和松开。通话期间不唤醒。 |
| 其他 | 交还车机。原有 Android 自定义按键和双击路径继续处理各自的事件。 |

时长按 `eventTime - downTime` 和系统 `ViewConfiguration.getLongPressTimeout()` 判断，同时识别长按标志。监听就绪时 Android 上下曲副本只消费。服务不可用时，前台窗口和媒体会话共用短按识别器，此时也可能收到外接设备按键。语音按同一次按压去重，保留 Android 系统语音键和学习键。爱趣听 code 2 只有按下事件，只确认收到，code 1 的界面控制保持独立。

## 生命周期与诊断

参照[先锋服务协议](https://github.com/ppxpp/DiPlay-for-Camry/blob/main/shared/src/main/java/com/shilapi/xcertplay/vehicle/adapters/pioneer/PioneerKeyManagerClient.kt)，注册事务 1 使用参数 5，注销事务 2 使用同一监听器。后台串行注册，注册失败或服务死亡后从 250 ms 开始指数退避，最多间隔 8 秒。断开、更换会话或关闭时立即使旧回调失效，取消重试并异步注销。不同注册的按下与松开不能配对。

使用 `adb logcat -s DiPlay-Vehicle` 及调试状态 `steeringWheel` 核对注册、断线、重试和恢复。媒体来源为 `vehicle_key_manager`、`camry_android` 或 `vehicle_companion`。命令入队不能证明手机执行成功。

## 驻车验收

- 在前台和后台分别短按上一曲、下一曲各三次，快速连按两次应切两首。按住至超过系统阈值再松开，按下和松开均不得切歌。重复测试 Android 副本和爱趣听中转。
- 短按语音检查原车功能。长按检查 Siri 是否只唤醒一次、能否收音、微信是否弹出。若固件在按下时已启动原车应用，后续消费无法撤回启动。保留原车微信和应用包名。
- 验证未连接、通话中、按住期间切换会话、服务未就绪和服务恢复。旧按压不得进入新会话，服务恢复无需重连。若固件不发送 Android 副本，服务不可用期间对应按键无法使用。
