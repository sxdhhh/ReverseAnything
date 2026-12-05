# Xposed / LSPosed 入口类不能被混淆，否则框架按名字找不到
-keep class dev.webinject.mcp.xposed.** { *; }
-keep class dev.webinject.mcp.mcp.** { *; }

# libxposed 的接口实现
-keep class * implements io.github.libxposed.api.XposedInterface { *; }
-keepclassmembers class * implements io.github.libxposed.api.XposedInterface { *; }

# 序列化模型
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.webinject.mcp.**$$serializer { *; }
-keepclassmembers class dev.webinject.mcp.** {
    *** Companion;
}
-keepclasseswithmembers class dev.webinject.mcp.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 注入用的 JS 资源按名字读，不能压缩
-keep class dev.webinject.mcp.inject.** { *; }