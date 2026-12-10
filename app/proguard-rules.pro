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

# jcifs-ng 依赖 BouncyCastle（NTLM 的 MD4、SPNEGO 的 ASN.1）与 slf4j：
# BC Provider 以类名字符串注册算法，R8 改名/裁剪会令 MD4 等算法找不到实现；
# slf4j 按固定类名找 StaticLoggerBinder。两者必须整包保留原名。
-keep class org.bouncycastle.** { *; }
-keep class org.slf4j.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
# jcifs 的 Kerberos/servlet 类在 Android 上不存在，NTLM 路径不会加载，仅消警告
-dontwarn javax.security.auth.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.servlet.**
