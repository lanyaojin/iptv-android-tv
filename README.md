# IPTV（Android TV · 双 App）

打开电视就是直播频道。基于 media3/ExoPlayer，内置 FFmpeg MP2 解码（预编译 `libffmpegJNI.so`，四 ABI），H.264/HEVC 走硬件解码。

同一源码双 flavor，两个独立 App，可共存：

| | 电信IPTV | 网络IPTV |
|---|---|---|
| 包名 | `com.ying.iptv` | `com.ying.iptv.network` |
| 图标 | 白底蓝标 | 蓝底白标 |
| 定位 | 本地组播源：GOP 缓存快切、相邻频道预热、回看、NAS 电影 | 公网聚合源：缓冲门、线路降级/换线、UI 高可读 |
| 构建 | `:app:assembleTelecomRelease` | `:app:assembleNetworkRelease` |

版本 1.2.5（versionCode 26），minSdk 21 / targetSdk 34 / compileSdk 35。

## 功能

- 直播：分组频道列表、频道号、多源合并（默认最清晰源、左键切源并记忆）、收藏、上下左右选台、旧台续播到新台首帧（切台不黑屏）
- 回看（电信版）：节目单面板、左右键快退/快进 30 秒、进度条 OSD、确认键暂停
- 音频：FFmpeg 直解 MP2 + 增益（默认 3.0x 软限幅防破音），无需服务端转码
- 画面：比例四档、亮度补偿、色彩范围（BT.709 limited/full）
- 添加源：手动输入，或电视显示二维码、手机扫码打开输入网页提交
- NAS 电影（电信版）：SMB 浏览、海报墙、.strm 播放、断点续播

## 构建

公开源码不含任何私有源地址。本地构建可预置默认源：

```bash
./gradlew :app:assembleTelecomRelease -PtelecomSourceUrl=<你的M3U地址>
./gradlew :app:assembleNetworkRelease -PnetworkSourceUrl=<你的M3U地址>
```

签名：`local.properties` 配置 `storeFile/keyAlias/storePassword/keyPassword` 时用 release 签名，否则回退 debug 签名。`local.properties` 与 keystore 不进仓库。
