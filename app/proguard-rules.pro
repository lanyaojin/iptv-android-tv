# media3 / exoplayer
-dontwarn androidx.media3.**
-keep class androidx.media3.** { *; }

# 反射创建的扩展模块（HLS/DASH/解码器）
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.extractor.** { *; }
-keep class androidx.media3.decoder.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }

# 扫码 Activity 由 Manifest 声明、由框架反射创建，显式保留避免 R8 误删
-keep class com.journeyapps.barcodescanner.** { *; }
-keep class com.google.zxing.** { *; }

# jcifs-ng：内部通过反射与反射式配置加载 SMB 实现，release 必须保留
-keep class jcifs.** { *; }
-dontwarn jcifs.**

# 应用自身
-keep class com.ying.iptv.** { *; }

# 保留注解与内部类
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
