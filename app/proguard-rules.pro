# 保留行号信息便于崩溃定位，但隐去源文件名（避免泄露工程结构）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# OkHttp / Okio 自带 consumer rules，这里只补一条兼容性声明
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
