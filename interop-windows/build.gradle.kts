import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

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
    "-lwinmm"
)
tasks.withType(KotlinNativeCompile::class).configureEach {
    for (arg in nativeLinkerArgs) {
        compilerOptions.freeCompilerArgs.addAll("-linker-option", arg)
    }
}
tasks.withType(KotlinNativeLink::class).configureEach {
    dependsOn(":platform-windows:prepareStbVorbis")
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
