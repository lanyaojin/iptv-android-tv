# IPTV（直播 + NAS 媒体库 · Android TV）

打开电视就是直播频道，也能直接看 NAS 里的电影。基于公开版 media3/ExoPlayer，不依赖任何私有 AAR，可独立编译。

- 包名：`com.ying.iptv`　版本：`1.1.2 (13)`　minSdk 21 / targetSdk 34 / compileSdk 35
- 产物：`app/build/outputs/apk/release/app-release.apk`（含 FFmpeg JNI，覆盖 arm64-v8a / armeabi-v7a / x86 / x86_64 四个 ABI）
- **FFmpeg 扩展**：内置 FFmpeg 6.0 解码扩展（四个 ABI 的 `libffmpegJNI.so`，启用 mp1/mp2/mp3 解码器）。Java 层取自 `androidx/media` 1.5.1 官方源码，放在 `app/src/main/java/androidx/media3/decoder/ffmpeg/`，并把 `AUDIO_MPEG_L2` 正确映射到 `mp2`；Maven 不分发 `media3-exoplayer-ffmpeg`，因此用「Maven media3 1.5.1 AAR + 官方扩展 Java 源码 + 预编译 .so」的方式集成。ExoPlayer 以 `EXTENSION_RENDERER_MODE_ON` 使用它：H.264/HEVC 等仍走 MediaCodec 硬件解码（流畅），只有 MediaCodec 不支持的 **MP2（MPEG-1 Layer II）** 音频才由 FFmpeg 兜底解码。
- **画面调节**：设置页提供「亮度补偿」滑杆（-20..+20，只作用于视频输出层）与「色彩范围」（自动 / BT.709 limited / BT.709 full），用于修正**缺少色彩元数据的 H.264 组播流**偏暗的问题；默认「自动」不覆盖设备行为。
- **画面比例**：四档切换（原始 / 拉伸全屏 / 裁剪全屏 / 自适应）。SD 频道（4:3）在 16:9 电视上默认裁剪全屏，不留左右黑边；HD/4K 保持原始比例；记住每个频道的用户选择。
- **直连源音量**：直连播放源音量增益默认 3.0x（可调），解决部分直连源音量过小的问题。
- **半透明设置/分类**：设置页是半透明悬浮 Activity，频道分类浮层也是半透明遮罩，打开时节目继续播放且背后视频可见。
- 无预置源：首次启动进入引导页，在设置里填入你自己的 M3U/M3U8 直播源地址即可

## 遥控器操作

| 按键 | 作用 |
|---|---|
| 上下键 / 频道键 | 上一个 / 下一个频道 |
| OK | 打开频道列表；多源频道先弹出源选择；播放失败时重试 / 换下一条线路 |
| 数字 0 | 多源频道切换当前频道的下一个源（SD/HD 切换），横幅显示源名 |
| 左键 | 播放态切换当前频道的下一条线路 |
| 右键 | 打开频道列表 |
| 返回 | 关闭列表 → 再按两次退出应用 |
| 菜单键 | 打开设置 |
| 数字键 | 直接输入频道号（3 位内，1.2 秒后自动跳转） |
| INFO 键 | 显示频道信息栏（含时钟） |
| 列表内长按 OK | 收藏 / 取消收藏 |

## 直播功能

- **打开即播**：记住上次频道；首次启动播第 1 个台。
- **分组频道列表**：左侧分类（全部 / 我的收藏 / 各分组），右侧 4 列频道卡片，带台标。
- **智能归类**：按 `tvg-id` / 频道名把「央视频」并入「央视」，纠正误分到央视频组的卫视、CGTN、CETV，并归并源站的「娱乐时尚 / 娱乐综艺 / 抖音 / 虎牙」以及港澳台、海外等地域分组；「澳门莲花卫视」等地域频道不会被「卫视」关键词抢走。
- **后台规则同步**：刷新订阅时自动读取同源 admin 的 `/api/group-keyword-rules`（关键字自动分组规则），并缓存到本地；后台改规则无需重编译 APK，接口不可用则静默退回内置规则。
- **多源合并**：同一频道的多条来源（如 CCTV1 与 CCTV1HD）合并为一个频道，优先选清晰的源；OK 弹源选择、0 键轮换；换台横幅与信息栏显示当前源名；记住每个频道上次选择的源。
- **多线路合并**：同一频道的多条线路（如 CCTV1 的央视频 + 咪咕）合并为一个频道，OK 弹线路选择、左键轮换；换台横幅与信息栏显示当前线路名。
- **线路记忆**：记录每个频道上次稳定播放的线路，换台回来时直接用这条，不再每次都回到可能不稳定的首条线路（关闭「记住上次频道」时仍保留本次运行内的记忆）。
- **无缝切台**：双播放器预加载，旧台继续播到新台首帧就绪再切，切换过程不黑屏，感知只是操作延迟。切台约 1 秒。
- **容错解析**：支持 `tvg-id` / `tvg-name` / `tvg-logo` / `group-title` / `#EXTGRP`，频道名含逗号、BOM、GBK 编码、CRLF 均可解析；忽略 `#EXTVLCOPT`、`#KODIPROP`。
- **断流重连**：连接超时/5xx/403 等可恢复错误自动重试 3 次（0.8s / 1.6s / 2.4s 退避）；HTTP 400/401/404/410、内容不是视频流、HLS 清单解析失败等确定性错误立即提示，不空等。
- **快速换线**：多线路频道首轮失败立即切到下一条线路（不再空等 3 次重连），并显示「正在切换线路」提示；一圈线路都失败后回到最稳线路做一次完整重连兜底，仍失败才提示。带频次限制，抖动源不会无限换线。失败后按 OK 可手动重试 / 换线。
- **直播缓冲**：按 HLS 短直播窗口调整缓冲（15s / 30s 目标，起播阈值 500ms，播放中再缓冲恢复阈值 2000ms）：换台起播保持快，播放中断流时给 1 秒余量减少卡顿。
- **HLS 识别**：除 `.m3u8` 外，也识别 `/hls/`、`/live/`、`/relay/`、`/proxy/` 等中转路径，以及末段为纯数字或无扩展名的中转地址（咪咕数字代理会 302 到带签名的 m3u8）；明确的文件流后缀（`.ts`/`.mp4` 等）仍按渐进式处理。
- **后台恢复**：从主屏/其他应用返回时自动恢复播放。
- **离线兜底**：直播源缓存 6 小时；网络异常时自动使用旧缓存，保证有台可看。
- **源管理**：多源增删改切换、强制刷新、记忆开关。

## NAS 媒体库（1.1.0 新增）

不用机顶盒，直接在电视上看 NAS 里的电影和视频。

- **SMB 浏览**：在设置里填 NAS 的 SMB 地址（主机、共享、账号密码），直接浏览 NAS 文件夹。
- **海报墙**：电影按海报墙展示，带封面、标题。
- **.strm 播放**：支持 `.strm` 直链文件，点击即播（直连播放，不经过转码）。
- **断点续播**：上次看到一半的片子，回来接着播。
- **点播目录**：支持 NAS 点播目录浏览（VOD Catalog），按分类找片。

## 编译

前置：JDK 17+（本项目用 21 验证）、Android SDK Platform 35 + Build-Tools 35.0.0。

media3 使用 Maven 官方 AAR（`androidx.media3:media3-exoplayer / -hls / -ui:1.5.1`）。FFmpeg 扩展不通过 Maven 分发（`media3-exoplayer-ffmpeg` 不存在），因此：

- `app/src/main/java/androidx/media3/decoder/ffmpeg/` 放入 `androidx/media` **1.5.1** 标签的 5 个 Java 源文件（`FfmpegLibrary` 需把 `AUDIO_MPEG_L2` 映射到 `mp2`；源码里的 checkerframework `@MonotonicNonNull` 改成 `androidx.annotation.Nullable`，避免引入 compileOnly 依赖）。
- `app/src/main/jniLibs/<abi>/libffmpegJNI.so` 放入四个 ABI 的预编译库（由 media 1.5.1 的 `build_ffmpeg.sh` 配 FFmpeg 6.0 + NDK r26b 生成，启用 mp1/mp2/mp3）。
- `DefaultRenderersFactory` 通过反射加载 `FfmpegAudioRenderer`，`proguard-rules.pro` 已保留 `androidx.media3.decoder.ffmpeg.**`，R8 不会移除。

这样无需同级的 media 源码检出、无需本机 NDK/CMake 即可直接构建：

```bash
# local.properties（已在 .gitignore 中，勿提交）
#   sdk.dir=...
# 有发布密钥库时可另外配置 storeFile/keyAlias/storePassword/keyPassword；
# 未配置时 release 使用 Android 调试签名（仅供验证，不适合正式分发）。

./gradlew :app:assembleRelease --no-daemon
# 可选：希望首次启动就自动加载自己的直播源（仅本机使用，勿把地址写进仓库）
./gradlew :app:assembleRelease --no-daemon -PdefaultSourceUrl=<你的M3U地址>
```

产物：`app/build/outputs/apk/release/app-release.apk`。

签名证书：未提供发布密钥库时 APK 使用调试签名；正式分发请用同一发布证书签名，以便后续升级安装。

## 安装到电视

```bash
# 电视：设置 → 关于 → 连点版本号开启开发者选项 → 打开 USB 调试
adb connect <电视IP>:5555
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.ying.iptv/.MainActivity
```

## 代码结构

```
app/src/main/java/com/ying/iptv/
├── MainActivity.java              直播页：播放、换台、频道列表浮层、按键处理
├── SettingsActivity.java          设置：源管理、刷新、记忆、关于、NAS 配置
├── data/
│   ├── Channel.java               频道模型（含收藏 key、频道号）
│   ├── ChannelQuality.java        频道清晰度（SD/HD）
│   ├── Playlist.java              分组索引与按号查找
│   ├── M3uParser.java             M3U/M3U8 容错解析（纯 Java，可单测）
│   ├── Source.java                源配置
│   ├── Prefs.java                 本地偏好（源、上次频道、稳定线路、收藏）
│   ├── GroupRules.java            分组归类规则（内置 + admin 后台规则同步）
│   └── PlaylistRepository.java    下载 + 6h 缓存 + 失败回退 + 编码嗅探 + 规则缓存
├── player/
│   ├── PlayerController.java      ExoPlayer 封装：HLS/Progressive 建源、缓冲、重连
│   ├── SeamlessSwitchController.java  双播放器无缝切台
│   ├── SwitchState.java           切台状态
│   ├── AspectRatioPolicy.java     画面比例四档（原始/拉伸/裁剪/自适应）
│   ├── AudioGain.java             直连源音量增益
│   ├── GainAudioProcessor.java    音量增益音频处理器
│   └── ColorInfoRenderersFactory.java  缺色彩元数据时显式指定 BT.709 limited/full
├── nas/
│   ├── NasBrowser.java            NAS 浏览接口
│   ├── SmbNasBrowser.java         SMB 浏览实现
│   ├── SmbConfig.java             SMB 配置（主机、共享、账号密码）
│   ├── SmbDataSource.java         SMB 数据源
│   ├── NasEntry.java              NAS 条目（文件/文件夹）
│   ├── MediaType.java             媒体类型
│   ├── StrmParser.java            .strm 文件解析
│   └── TitleCleaner.java          标题清理
├── vod/
│   ├── VodApi.java                点播目录接口
│   ├── VodCatalog.java            点播目录
│   ├── VodItem.java               点播条目
│   └── PendingVodApi.java         待处理点播接口
└── ui/                            ChannelAdapter / GroupAdapter / ImageLoader / PosterLoader / VodAdapter
```

## 版本历史

| 版本 | 内容 |
|---|---|
| v1.0.0 | 仅直播 Android TV 应用：打开即播、分组列表、智能归类、多线路合并、断流重连 |
| v1.0.1 | 修复电视图标、加固播放与重试逻辑 |
| v1.0.8 | 分类规则与播放稳定性集中修正：11 个原始分组归并为 11 组（实际 19 组收敛）、多线路快速切换、线路记忆、30 项单元测试 |
| v1.1.0 | NAS 媒体库：SMB 浏览、海报墙、.strm 播放、断点续播 |
| v1.1.1 | 无缝切台：双播放器，旧台播到新台首帧就绪再切，不黑屏 |
| v1.1.2 | 审查修复 6 项（S1 双视频层换位、S2 归并基名优先、S3 SMB 会话复用、M1 pendingChannel 分离、M2 恢复统一、小米遥控器切源适配＋左键切源横幅显示源名），95 项单元测试全绿 |

## 已知限制

- 暂不支持 EPG 节目单、回看（源里已有 `catchup` 参数，后续可接）、时移、多屏。
- 内置分类规则仍需重新编译才能改；可在 admin 后台配置「关键字自动分组规则」，刷新订阅即可覆盖内置规则，无需改 APK。
- 后台规则只对同源 `M3U` 地址生效（按 scheme + host 取 `/api/group-keyword-rules`）；换用第三方源时只用内置规则。
- 源地址编辑走系统输入法，电视遥控器输入不便；建议在设置里改一次即可，或用外接键盘。
- 仅实现直播 + NAS 点播，弹幕/MPV 软解等 fork 功能不在此工程内。
- 部分 H.264 组播流缺少色彩元数据（前端编码器未写 VUI），需在设置里手动选色彩范围/亮度补偿。

## 模拟器实测结论（2026-11-10）

环境：Android TV 9 (API 28) x86_64 模拟器，1920×1080@320dpi（与小米电视同分辨率/密度档）。

| 验证项 | 结果 |
|---|---|
| 安装 / 启动 / 打开即播 | ✅ |
| HLS H.264 全屏播放（公共测试流） | ✅ 画面清晰，软硬解均走通 |
| 频道列表：分组面板 + 卡片网格 + 聚焦边框 | ✅ |
| 长按 OK 收藏（★标记、计数、Toast） | ✅ |
| 收藏分组过滤 | ✅ |
| 上下键切台 + 换台横幅（编号+台名） | ✅ |
| 数字键直选频道 | ✅ |
| 播放失败自动重连 3 次 + 错误提示 | ✅ |
| 空源引导页（聚焦"设置"按钮） | ✅ |
| 双击返回退出 | ✅ |
| 菜单键进设置、源管理 | ✅ |

注意：测试中发现部分局域网中转服务（如自建 NAS 直播聚合）会对媒体地址校验请求来源——本机访问正常（200），模拟器 NAT 出口被拒（403），与播放器无关；电视在内网直连不受影响。模拟器联测请用公共测试流，或把模拟器出口加入中转服务白名单。
