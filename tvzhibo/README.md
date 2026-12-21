# 电视直播 (TVZhibo)
tvOS 独立工程，AVPlayer+VLCKit 双核（HLS/1905 走 AVPlayer，电信 MPEG-TS 走 VLCKit）。
0.1.3：彻底移除 KSPlayer（2.3.4 FFmpeg 核在 tvOS 27.3 首帧闪退实证），
双核抽象借鉴 Leplayer 直播部分（MIT），EPG/回看/多源合并自有。
功能：直播+回看+节目单，APTV式三栏，源优先级机顶盒高清>SD>1905高清>一般，GOP8086快切。
订阅 http://192.168.6.2:8080/iptv.m3u（及 aptv.m3u/1905/tvod 服务端契约）。
来源声明见 NOTICE。
