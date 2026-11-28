# NoteWeaver
![License](https://img.shields.io/badge/license-GPL--3.0--or--later-blue)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin)

> [!IMPORTANT]
> 本项目使用了 **AI 辅助开发**，架构设计、验收与最终决策由开发者主导

**NoteWeaver** 是一个从 [Zalith Launcher 2](https://github.com/ZalithLauncher/ZalithLauncher2) 中拆分独立的 [Minecraft](https://www.minecraft.net/) **音符盒（NBS）音乐播放核心库**


## ✨ 特性

* NBS 谱面解析与 `SongTimeline` 时间线（48 kHz 输出、曲内循环、自然结束序号）
* 单线程命令队列实时混音，母线效果器（滤波 / 回声 / 混响）
* 曲库扫描、选曲代际、四种播放模式与 shuffle history



## 🧩 模块结构

| 模块 | 说明 |
|-----------------------------------|------|
| `core`                            | 解析、时间线、混音核心、效果器、控制器/协调器（jvm + mingwX64） |
| `provider-minecraft`              | Minecraft assets 音源索引与音源定位（jvm + mingwX64） |
| `platform-android`                | `AudioTrack` / `MediaCodec` 后端与 Activity 生命周期中间层 |
| `platform-windows`                | JVM 目标：Java Sound + J-Ogg；Native 目标：waveOut + stb_vorbis |
| `interop-windows`                 | 公开 C ABI 的 `noteweaver.dll`（仅 mingwX64） |

模块依赖方向：
- `platform-android` → `core`
- `interop-windows` → `platform-windows` → `core`
- `provider-minecraft` → `core`



## 📦 构建方式（开发者）

> 以下内容适用于希望接入或自行构建本库的用户。

### 环境要求

* JDK 17
* Gradle Wrapper（仓库自带）
* Windows 原生目标（mingwX64）额外需要 PATH 中的 MinGW `gcc`、`dlltool`；运行 C++ smoke 还需 `g++`

### 常用命令

完整构建（含全部测试）
```bat
gradlew.bat build
```

生成 noteweaver.dll、.def 与 import library
```bat
gradlew.bat :interop-windows:assemble
```

MinGW debug import library
```bat
gradlew.bat :interop-windows:generateDebugImportLibrary
```

MinGW release import library
```bat
gradlew.bat :interop-windows:generateReleaseImportLibrary
```

真实 C++ 消费 smoke（访问真实游戏目录与声卡）
```bat
gradlew.bat :interop-windows:cppSmoke
```


构建产物位于 `interop-windows/build/bin/mingwX64/{debugShared,releaseShared}/`，包含 `noteweaver.dll`、公开头副本 `noteweaver.h` 与 MinGW import library `libnoteweaver.dll.a`；分发只需公开 `noteweaver.h` 与 `noteweaver.dll`（MSVC 用户可由 `noteweaver.def` 生成对应 import library）。



## 📥 依赖接入

发布版本以 GitHub tag 为准，JitPack 在首次被解析时在线构建。

```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.MovTery.noteweaver-lib:noteweaver-core:${version}")
    implementation("com.github.MovTery.noteweaver-lib:noteweaver-provider-minecraft:${version}")
    implementation("com.github.MovTery.noteweaver-lib:noteweaver-android:${version}")               // Android
    implementation("com.github.MovTery.noteweaver-lib:noteweaver-platform-windows:${version}")      // Windows（JVM / Native 按目标自动解析）
}
```

C ABI 的 `noteweaver.dll` 不经 Maven 分发，请从 [Releases](https://github.com/MovTery/noteweaver-lib/releases) 获取。



## 🔌 接入要点

* **Android**：组合 `core` + `platform-android` + `provider-minecraft`，由 `AndroidNbsPlayerFactory` 创建 sample bank 与 engine，可选 `ActivityNbsPlayer` 承接生命周期。
* **Windows JVM**：组合 `core` + `platform-windows` + `provider-minecraft`，由 `WindowsNbsPlayerFactory` 创建（Java Sound + J-Ogg 解码）。
* **Windows 原生**：`platform-windows` 的 mingwX64 目标提供 waveOut + stb_vorbis 工厂，可生成无 JVM 依赖的可执行程序。
* **C/C++**：包含公开头 `interop-windows/include/noteweaver.h` 并链接 `noteweaver.dll`。

最小编译示例（MinGW GCC）：

```bat
g++ -std=c++17 -I<include-dir> app.cpp -L<dll-dir> -lnoteweaver -o app.exe
```



## 📜 License

本项目代码遵循 **[GPL-3.0-or-later](LICENSE)** 开源协议。

## 引用开源项目

本项目使用以下开源库:

| Library                               | Copyright                                        | License              | Official Link                                              |
|---------------------------------------|--------------------------------------------------|----------------------|------------------------------------------------------------|
| kotlinx-coroutines                    | Copyright © JetBrains s.r.o.                     | Apache 2.0           | [链接↗](https://github.com/Kotlin/kotlinx.coroutines)       |
| kotlinx-serialization-json            | Copyright © JetBrains s.r.o.                     | Apache 2.0           | [链接↗](https://github.com/Kotlin/kotlinx.serialization)    |
| Okio                                  | Copyright © Square, Inc.                         | Apache 2.0           | [链接↗](https://square.github.io/okio/)                     |
| J-Ogg Vorbis                          | Copyright © Tor-Einar Jarnbjo                    | J-Ogg License        | [链接↗](https://github.com/stephengold/j-ogg-all)           |
| stb_vorbis                            | Copyright © Sean Barrett                         | MIT / Public Domain  | [链接↗](https://github.com/nothings/stb)                    |
