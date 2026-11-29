import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    mingwX64 {
        binaries {
            sharedLib {
                baseName = "noteweaver"
            }
        }
        compilations.getByName("main") {
            cinterops.create("abi") {
                defFile = file("src/nativeInterop/cinterop/noteweaver_abi.def")
                includeDirs("$projectDir/include")
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":core"))
            implementation(project(":platform-windows"))
            implementation(project(":provider-minecraft"))
            implementation(libs.kotlinx.serialization.json)
        }
        val mingwX64Test by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

// platform-windows 的原生实现需要 stb_vorbis 静态库和 winmm。
val nativeLinkerArgs = listOf(
    "-L${rootProject.file("platform-windows/build/nativeVendor").absolutePath}",
    "-lstb_vorbis",
    "-lwaveout_device_bridge",
    "-lwinmm",
    "-lole32",
    "-luuid"
)
tasks.withType(KotlinNativeCompile::class).configureEach {
    for (arg in nativeLinkerArgs) {
        compilerOptions.freeCompilerArgs.addAll("-linker-option", arg)
    }
}
tasks.withType(KotlinNativeLink::class).configureEach {
    dependsOn(":platform-windows:prepareStbVorbis")
    dependsOn(":platform-windows:prepareWaveOutDevices")
}

val importLibraries = listOf("Debug" to "debugShared", "Release" to "releaseShared").map { (variant, directory) ->
    tasks.register("generate${variant}ImportLibrary") {
        val binaryDir = layout.buildDirectory.dir("bin/mingwX64/$directory")
        val defFile = binaryDir.map { it.file("noteweaver.def").asFile }
        val importLibrary = binaryDir.map { it.file("libnoteweaver.dll.a").asFile }
        val publicHeader = binaryDir.map { it.file("noteweaver.h").asFile }
        dependsOn("link${variant}SharedMingwX64")
        inputs.file(defFile)
        inputs.file(file("include/noteweaver.h"))
        outputs.files(importLibrary, publicHeader)
        doLast {
            providers.exec {
                commandLine(
                    "dlltool",
                    "-d", defFile.get().absolutePath,
                    "-D", "noteweaver.dll",
                    "-l", importLibrary.get().absolutePath
                )
            }.result.get()
            publicHeader.get().writeText(file("include/noteweaver.h").readText())
        }
    }
}
tasks.named("assemble") {
    dependsOn(importLibraries)
}

val nativeSdkPackages = listOf("Debug" to "debugShared", "Release" to "releaseShared").map { (variant, directory) ->
    val binaryDir = layout.buildDirectory.dir("bin/mingwX64/$directory")
    val dll = binaryDir.map { it.file("noteweaver.dll") }
    val defFile = binaryDir.map { it.file("noteweaver.def") }
    val publicHeader = binaryDir.map { it.file("noteweaver.h") }
    val importLibrary = binaryDir.map { it.file("libnoteweaver.dll.a") }
    val license = rootProject.file("LICENSE")
    val notices = rootProject.file("THIRD_PARTY_NOTICES.md")
    val manifest = layout.buildDirectory.file("nativeSdk/$variant/manifest.json")
    val generateManifest = tasks.register("generate${variant}NativeSdkManifest") {
        dependsOn("generate${variant}ImportLibrary")
        inputs.files(dll, defFile, publicHeader, importLibrary, license, notices)
        outputs.file(manifest)
        // Git commit and dirty state are metadata inputs that Gradle cannot infer here.
        outputs.upToDateWhen { false }
        doLast {
            val sourceCommit = providers.exec {
                commandLine("git", "-C", rootDir.absolutePath, "rev-parse", "HEAD")
            }.standardOutput.asText.get().trim()
            val sourceDirty = providers.exec {
                commandLine("git", "-C", rootDir.absolutePath, "status", "--porcelain")
            }.standardOutput.asText.get().isNotBlank()
            val exports = defFile.get().asFile.readLines()
                .map { it.trim() }
                .filter { it.startsWith("nw_") }
            val files = linkedMapOf(
                "bin/noteweaver.dll" to dll.get().asFile,
                "include/noteweaver.h" to publicHeader.get().asFile,
                "lib/libnoteweaver.dll.a" to importLibrary.get().asFile,
                "licenses/LICENSE" to license,
                "licenses/THIRD_PARTY_NOTICES.md" to notices
            )
            val exportsJson = exports.joinToString(", ") { "\"$it\"" }
            val jsonLines = buildList {
                add("{")
                add("  \"schemaVersion\": 1,")
                add("  \"sdkVersion\": \"${project.version}\",")
                add("  \"sourceCommit\": \"$sourceCommit\",")
                add("  \"sourceDirty\": $sourceDirty,")
                add("  \"abiVersion\": 1,")
                add("  \"target\": \"windows-x64\",")
                add("  \"buildType\": \"${variant.lowercase()}\",")
                add("  \"exports\": [$exportsJson],")
                add("  \"files\": {")
                files.entries.forEachIndexed { index, (name, file) ->
                    val comma = if (index < files.size - 1) "," else ""
                    add("    \"$name\": { \"sha256\": \"${file.sha256()}\" }$comma")
                }
                add("  }")
                add("}")
            }
            manifest.get().asFile.apply {
                parentFile.mkdirs()
                writeText(jsonLines.joinToString("\n", postfix = "\n"))
            }
        }
    }
    tasks.register<Zip>("package${variant}NativeSdk") {
        group = "distribution"
        description = "Packages the $variant NoteWeaver Windows x64 native SDK."
        dependsOn(generateManifest)
        from(manifest)
        from(dll) { into("bin") }
        from(publicHeader) { into("include") }
        from(importLibrary) { into("lib") }
        from(license) { into("licenses") }
        from(notices) { into("licenses") }
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        archiveFileName.set("noteweaver-native-windows-x64-${project.version}-${variant.lowercase()}.zip")
    }
}

tasks.register("nativeSdk") {
    group = "distribution"
    description = "Packages debug and release Windows x64 native SDK archives."
    dependsOn(nativeSdkPackages)
}

fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}

tasks.register("cppAbiLayout") {
    group = "verification"
    val source = file("tests/cpp/abi_layout.cpp")
    val header = file("include/noteweaver.h")
    val executable = layout.buildDirectory.file("cpp/noteweaver-abi-layout.exe")
    inputs.files(source, header)
    outputs.file(executable)
    doLast {
        executable.get().asFile.parentFile.mkdirs()
        providers.exec {
            commandLine(
                "g++",
                "-std=c++17",
                "-I${header.parent}",
                source.absolutePath,
                "-static-libgcc",
                "-static-libstdc++",
                "-o", executable.get().asFile.absolutePath
            )
        }.result.get()
    }
}

tasks.register("cppLibraryScanSmoke") {
    group = "verification"
    val source = file("tests/cpp/library_scan_smoke.cpp")
    val header = file("include/noteweaver.h")
    val debugBinary = layout.buildDirectory.dir("bin/mingwX64/debugShared")
    val executable = layout.buildDirectory.file("cpp/noteweaver-library-scan-smoke.exe")
    dependsOn("generateDebugImportLibrary")
    inputs.files(source, header, debugBinary.map { it.file("libnoteweaver.dll.a") })
    outputs.file(executable)
    doLast {
        executable.get().asFile.parentFile.mkdirs()
        providers.exec {
            commandLine(
                "g++",
                "-std=c++17",
                "-municode",
                "-I${header.parent}",
                source.absolutePath,
                "-L${debugBinary.get().asFile.absolutePath}",
                "-lnoteweaver",
                "-static-libgcc",
                "-static-libstdc++",
                "-o", executable.get().asFile.absolutePath
            )
        }.result.get()
    }
}

tasks.register("cppSmoke") {
    group = "verification"
    val source = file("tests/cpp/session_smoke.cpp")
    val header = file("include/noteweaver.h")
    val debugBinary = layout.buildDirectory.dir("bin/mingwX64/debugShared")
    val executable = layout.buildDirectory.file("cpp/noteweaver-cpp-smoke.exe")
    dependsOn("generateDebugImportLibrary")
    inputs.files(source, header, debugBinary.map { it.file("libnoteweaver.dll.a") })
    outputs.file(executable)
    doLast {
        providers.exec {
            commandLine(
                "g++",
                "-std=c++17",
                "-municode",
                "-I${header.parent}",
                source.absolutePath,
                "-L${debugBinary.get().asFile.absolutePath}",
                "-lnoteweaver",
                "-static-libgcc",
                "-static-libstdc++",
                "-o", executable.get().asFile.absolutePath
            )
        }.result.get()
    }
}
