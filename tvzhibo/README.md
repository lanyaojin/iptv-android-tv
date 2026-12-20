# 电视直播 (TVZhibo)
tvOS 独立工程，KSPlayer 双核（KSAVPlayer 原生优先，KSMEPlayer FFmpeg 兜底，钉版 2.3.4）。
功能：直播+回看+节目单，APTV式三栏，源优先级机顶盒高清>SD>1905高清>一般，GOP8086快切。
订阅 http://192.168.6.2:8080/iptv.m3u（及 aptv.m3u/1905/tvod 服务端契约）。
来源声明：播放内核 KSPlayer (kingslay/KSPlayer, GPL)；部分机制移植/改写自 bobsupra/NuvioTVOS (GPL-3.0)，见 NOTICE。
0.1.0 bring-up：不自动播放上次频道，去隔行默认关，避免2.2.0首帧闪退路径。
