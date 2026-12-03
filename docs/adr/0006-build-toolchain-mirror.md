# ADR-0006 构建工具链复用与 HTTP 镜像约束

日期：2026-11-23 · 状态：已采纳（环境事实记录）

## 环境事实（开发机沙箱）
- 沙箱 **443 出站全部封锁**（curl / pwsh System.Net 均断，17ms 内失败）；**80 端口通**。
- 可用 Maven 源：`http://mirrors.huaweicloud.com/repository/maven/`（聚合 central+google），
  gradle 需 `isAllowInsecureProtocol = true`。TUNA 路径 404；aliyun/tencent 301→https 不可用。
- **已观测故障**：KSP gradle-plugin marker pom 经代理持续 502（curl 同 URL 恒 200）。
  应对：Room 注解处理器优先 KAPT（Kotlin 内置，无独立 marker）；确需新插件 marker 时先 curl 预热再构建；
  终极兜底 = 本地 file:// maven 仓库 + curl 预取构件（curl 通道 100% 稳定）。
- 工具链全部复用 wifiscope 安装（用户明令勿新装）：
  JDK17 `WS\_android\jdk\jdk-17.0.21+9`，SDK `WS\_android\sdk`（platform-34 + build-tools 34.0.0），
  Gradle `WS\_android\gradle\gradle-8.7`。**必须**设 `GRADLE_USER_HOME=WS\_android\gradle-home`
  （默认 ~/.gradle 沙箱不可写）。`org.gradle.vfs.watch=false`（native watcher error=5）。
  **`ANDROID_USER_HOME=WS\_android\home` 也必须设**（AGP 要写 `<????>\.android`，沙箱不可写，
  否则插件应用直接失败）。
- 构建配方（已验证 BUILD SUCCESSFUL）：
  `$env:JAVA_HOME / GRADLE_USER_HOME / ANDROID_USER_HOME` + `gradle.bat -p tripreel :app:assembleDebug --console=plain`。
- 版本基线（wifiscope 验证可构建）：AGP 8.5.2 / Kotlin 2.0.21 / compose-bom 2024.09.03 / compileSdk 34。

## 决定
- 在工作区内开发（沙箱可写免审批），里程碑收尾用 robocopy 同步到 `<????>\project\tripreel`。
- 新依赖引入前先 curl 探测镜像可用性与校验和（防软 404/半同步版本）。
- 用户拒绝过 danger-full-access 网络测试——不得重试该升级路径，方案只能在 80 端口内解决。

## 后果
- 换正常网络环境时删除华为镜像行即回退官方仓库（settings.gradle.kts 有注释锚点）。
- 无模拟器（磁盘余量 16GB），验证走真机 + 单测。
