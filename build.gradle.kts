// 顶层构建文件：插件版本统一在此声明，模块内 apply。
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21" apply false
    // Room 注解处理走 KAPT（KSP marker 在华为镜像经代理持续 502，ADR-0006）
    id("org.jetbrains.kotlin.kapt") version "2.0.21" apply false
    // id("com.google.devtools.ksp") version "2.0.21-1.0.28" apply false
}
