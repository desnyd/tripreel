# tripreel R8 规则（release minify）
# 原则：只保反射/JNI 入口，其余交给 R8。

# ---- kotlinx.serialization（备份 JSON / 高德 DTO 走运行时序列化）----
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.tripreel.**$$serializer { *; }
-keepclassmembers class com.tripreel.** {
    *** Companion;
}
-keepclasseswithmembers class com.tripreel.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ---- MapLibre GL（JNI 回调 + style/geojson 反射）----
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-dontwarn org.maplibre.android.**

# ---- 高德静态图/瓦片走 OkHttp（自带 consumer rules，这里只兜底）----
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---- 浏览器版的 HTTP 服务：Ktor 靠 ServiceLoader 和字段名反射工作，没有自带规则 ----
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**

# ---- 影片渲染：FilmOverlay/VehicleSprites 被 FilmEngine 直接引用，无反射；
#      但 Canvas 字体/emoji 走系统，无需 keep。Room/Compose 自带 consumer rules。----

# 崩溃堆栈可读（可选：出问题时临时打开 -keepattributes SourceFile,LineNumberTable 已在 optimize 模板保留行号）
