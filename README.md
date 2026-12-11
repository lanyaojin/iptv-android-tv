# 电信TV / 网络TV（Android TV · 双 App）

打开电视就是直播频道。基于 media3/ExoPlayer，内置 FFmpeg MP2 解码（预编译 `libffmpegJNI.so`，四 ABI），H.264/HEVC 走硬件解码。

同一源码双 flavor，两个独立 App，可共存：

| | 电信TV | 网络TV |
|---|---|---|
| 包名 | `com.ying.iptv` | `com.ying.iptv.network` |
| 图标 | 白底红标 | 白底蓝标 |
| 定位 | 本地机顶盒组播源主力：GOP 缓存快切、相邻频道预热、回看；可手动添加补充源融合补齐缺失频道 | 公网聚合源：默认咪咕线（流畅），央视频作手动可选高清源；大缓冲、失败自动换线 |
| 构建 | `:app:assembleTelecomRelease` | `:app:assembleNetworkRelease` |

版本 1.3.6（versionCode 37），minSdk 21 / targetSdk 34 / compileSdk 35。

## 功能

- 直播：分组频道列表、频道号、多源合并（默认最清晰源、左键切源并记忆）、收藏、上下左右选台；频道/设置面板半透明，播放不中断
- 电信TV：旧台续播到新台首帧（切台不黑屏）、GOP 缓存代理（源地址 `:8081/rtp/` 自动改走同主机 `:8084`）+ 相邻频道预热；隐藏低码率占位频道；回看节目单、左右键快退/快进 30 秒、进度条 OSD、确认键暂停
- 电信TV 双源融合（1.3.3–1.3.6）：设置里手动填写补充源地址（不预置），机顶盒源仍为默认主力；同频道排序 机顶盒源 > 清晰度高 > 连接速度好，补充源只补机顶盒没有的频道（如 CCTV8K）和作备源；补充线不进 GOP 预热，不牺牲换台速度；手动添加的补充源自动归位融合，不顶替主力源
- 网络TV（1.3.1–1.3.2）：按影视（FongMi TV）直播策略优化——单播放器切台释放带宽、失败自动恢复旧台、去缓冲门首帧即提交、缓冲 50s/50s/起播 2.5s/再缓冲 5s、强制最高支持码率、读超时 30 秒；公网源 HLS 直播偏移加大抗抖动；可选内网源（构建参数注入）
- 音频：FFmpeg 直解 MP2 + 增益（默认 3.0x 软限幅防破音），无需服务端转码
- 画面：比例四档、亮度补偿、色彩范围（BT.709 limited/full）
- 添加源：手动输入，或电视显示二维码、手机扫码打开输入网页提交
- 1.3.0 起移除 NAS 电影/SMB 入口，电信TV 专心直播+回看（VOD 接口占位保留）

## 构建

公开源码与公开 APK 不含任何私有源地址、内网预置、账号密码或 token。本地构建可用构建参数预置（不进仓库）：

```bash
./gradlew :app:assembleTelecomRelease -PtelecomSourceUrl=<你的M3U地址>
./gradlew :app:assembleNetworkRelease \
  -PnetworkSourceUrl=<你的M3U地址> \
  -PlanSourceUrl=<内网可选源地址> -PlogoBaseUrl=<透明台标库地址/>
```

不带参数时默认源为空，首次启动在 App 内手动添加即可；电信TV 补充源同样在 App 内手动填写。

签名：`local.properties` 配置 `storeFile/keyAlias/storePassword/keyPassword` 时用 release 签名，否则回退 debug 签名。`local.properties` 与 keystore 不进仓库。
