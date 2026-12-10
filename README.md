# 电信TV / 网络TV（Android TV · 双 App）

打开电视就是直播频道。基于 media3/ExoPlayer，内置 FFmpeg MP2 解码（预编译 `libffmpegJNI.so`，四 ABI），H.264/HEVC 走硬件解码。

同一源码双 flavor，两个独立 App，可共存：

| | 电信TV | 网络TV |
|---|---|---|
| 包名 | `com.ying.iptv` | `com.ying.iptv.network` |
| 图标 | 白底红标 | 白底蓝标 |
| 定位 | 本地组播源：GOP 缓存快切、相邻频道预热、回看、NAS 电影；隐藏低码率占位频道 | 公网聚合源：默认咪咕线（流畅），央视频作手动可选高清源；缓冲门、线路降级/换线 |
| 构建 | `:app:assembleTelecomRelease` | `:app:assembleNetworkRelease` |

版本 1.2.8（versionCode 29），minSdk 21 / targetSdk 34 / compileSdk 35。

## 功能

- 直播：分组频道列表、频道号、多源合并（默认最清晰源、左键切源并记忆）、收藏、上下左右选台、旧台续播到新台首帧（切台不黑屏）；频道/设置面板半透明，播放不中断
- 电信TV：隐藏名称以「低码率」开头的占位频道；回看节目单、左右键快退/快进 30 秒、进度条 OSD、确认键暂停
- 网络TV：默认咪咕线，央视频仅手动可选；加大缓冲吸收公网抖动
- 音频：FFmpeg 直解 MP2 + 增益（默认 3.0x 软限幅防破音），无需服务端转码
- 画面：比例四档、亮度补偿、色彩范围（BT.709 limited/full）
- 添加源：手动输入，或电视显示二维码、手机扫码打开输入网页提交
- NAS 电影（电信TV）：SMB 浏览、海报墙、.strm 播放、断点续播
- 1.2.8：双 App 图标缩小居中留白（仿 YouTube 横排）；修复 SMB 初始化失败（UTF-8 OEM 编码、空域传 null、保留 BouncyCastle/slf4j 原名，异常带类名与 cause 链）；无回看的多源频道确认键先出源选择、单源直接进；网络TV 优先按频道名映射透明台标库（`-PlogoBaseUrl=` 注入），无匹配回退源站 logo

## 构建

公开源码与公开 APK 不含任何私有源地址、SMB 地址或账号密码。本地构建可用构建参数预置（不进仓库）：

```bash
./gradlew :app:assembleTelecomRelease \
  -PtelecomSourceUrl=<你的M3U地址> \
  -PsmbHost=<NAS地址> -PsmbShare=<共享名> -PsmbPath=<目录> \
  -PsmbUser=<账号> -PsmbPass=<密码>
./gradlew :app:assembleNetworkRelease -PnetworkSourceUrl=<你的M3U地址> -PlogoBaseUrl=<透明台标库地址/>
```

不带参数时默认源与 SMB 预填均为空，首次启动在 App 内手动添加即可；SMB 预填仅作本机未填写时的回退，App 内填写优先。

签名：`local.properties` 配置 `storeFile/keyAlias/storePassword/keyPassword` 时用 release 签名，否则回退 debug 签名。`local.properties` 与 keystore 不进仓库。
