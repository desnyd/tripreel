// tripreel — 旅行行前助手 + 行后影片工具
// 仓库策略：本地优先、模块化分层、接口隔离（见 docs/adr/0001、0005）
pluginManagement {
    repositories {
        // 本机沙箱封锁 443 出站，依赖统一走华为云 80 端口聚合镜像（central + google）
        // 换到正常网络后删除该镜像行即可回退官方仓库（见 docs/adr/0006）。CI 不走明文镜像，直连官方
        if (System.getenv("CI") == null) maven("http://mirrors.huaweicloud.com/repository/maven/") {
            name = "HuaweiMirror"
            isAllowInsecureProtocol = true
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (System.getenv("CI") == null) maven("http://mirrors.huaweicloud.com/repository/maven/") {
            name = "HuaweiMirror"
            isAllowInsecureProtocol = true
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "tripreel"

// ---- 模块地图（ADR-0005）：随实现进度逐个启用 ----
include(":app")
include(":core:model")
include(":core:data")        // Room 持久层 + 仓库接口实现 + 设置/密钥
include(":core:domain")      // 行程体检规则、吸附匹配、纯业务逻辑（JVM，可单测）
include(":core:ai")          // LLM Provider 抽象：DeepSeek/OpenAI/Claude + OpenAI兼容自定义
include(":core:amap")        // 高德 Web 服务 API：POI/地理编码/路径/天气
include(":feature:map")      // MapLibre GL 画面：行程总览地图（M1），M2 复用它做影片渲染
include(":core:media")        // 媒体导入：EXIF 读取、MediaStore 选择、手动上传兜底
include(":core:track")        // 轨迹：GPX 解析、速度→载具推断、重采样（JVM，可单测）
include(":core:film")         // 虚拟时钟时间轴 + 运镜语法 + 离屏合成 + MediaCodec 导出
include(":core:web")          // 浏览器版：手机上的 HTTP 服务 + 网页（JVM，可单测，ADR-0010）
// TODO(M1): include(":feature:planner")  // 行前：AI 起草/编辑/体检/打包清单/路书导出
// TODO(M1): include(":feature:importer") // 抄作业导入：文本/截图 → POI 候选 → 校验上地图
// TODO(M2): include(":feature:media")    // 行后：照片归类/挂接 UI
// TODO(M2): include(":feature:filmstudio") // 影片预览/参数调整/导出 UI
// TODO(M1): include(":feature:settings") // 设置：AI Key、高德 Key、底图源、主题
