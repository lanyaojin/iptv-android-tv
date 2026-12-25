# 电信TV tvOS 试版

SwiftUI + VLCKit（8081 为 MPEG-TS，AVPlayer 不支持，故用 VLCKit）。
订阅 http://192.168.6.2:8080/aptv.m3u，分组列表，上下键换台，Menu 返回。

构建：GitHub Actions macos 未签名 IPA，产物 TelecomTV-unsigned.ipa。
侧载：atvloadly http://192.168.6.4:5533 上传 IPA，专用小号 Apple ID 签名，7 天自动续签。

<!-- build 2.2.1 retry after runner queue cancel 2026-12-25 -->
<!-- retry 2 -->
