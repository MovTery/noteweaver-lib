import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    `maven-publish`
}

val vendorDir = file("src/nativeVendor")
val vendorBuild = layout.buildDirectory.dir("nativeVendor")

// stb_vorbis
val prepareStbVorbis by tasks.registering {
    val cSource = vendorDir.resolve("stb_vorbis.c")
    val headerOut = vendorBuild.map { it.file("stb_vorbis.h") }
    val libOut = vendorBuild.map { it.file("libstb_vorbis.a") }
    inputs.file(cSource)
    outputs.file(headerOut)
    outputs.file(libOut)
    doLast {
        val lines = cSource.readLines()
        val startIdx = lines.indexOfFirst { it.startsWith("#ifndef STB_VORBIS_INCLUDE_STB_VORBIS_H") }
        val endIdx = lines.indexOfFirst { it.startsWith("#endif // STB_VORBIS_INCLUDE_STB_VORBIS_H") }
        require(startIdx >= 0 && endIdx > startIdx) { "stb_vorbis.c header section not found" }
        val header = headerOut.get().asFile
        header.parentFile.mkdirs()
        header.writeText(lines.subList(startIdx, endIdx + 1).joinToString("\n"))

        val obj = vendorBuild.get().file("stb_vorbis.o").asFile
        providers.exec {
            commandLine("gcc", "-c", "-O2", "-o", obj.absolutePath, cSource.absolutePath)
        }.result.get()
        providers.exec {
            commandLine("ar", "rcs", libOut.get().asFile.absolutePath, obj.absolutePath)
        }.result.get()
    }
}

val prepareWaveOutDevices by tasks.registering {
    // The bridge compiles against Windows headers, so only MinGW hosts can build it;
    // JVM/AAR/klib publication (Linux CI) never links native targets and skips it.
    onlyIf { org.jetbrains.kotlin.konan.target.HostManager.hostIsMingw }
    val source = vendorDir.resolve("waveout_device_bridge.c")
    val header = vendorDir.resolve("waveout_device_bridge.h")
    val objectFile = vendorBuild.map { it.file("waveout_device_bridge.o") }
    val library = vendorBuild.map { it.file("libwaveout_device_bridge.a") }
    inputs.files(source, header)
    outputs.files(objectFile, library)
    doLast {
        providers.exec {
            commandLine("gcc", "-c", "-O2", "-o", objectFile.get().asFile.absolutePath, source.absolutePath)
        }.result.get()
        providers.exec {
            commandLine("ar", "rcs", library.get().asFile.absolutePath, objectFile.get().asFile.absolutePath)
        }.result.get()
    }
}

kotlin {
    jvm()
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
        }
        val jvmMain by getting {
            dependencies {
                implementation(libs.j.ogg.vorbis)
            }
        }
        val jvmTest by getting {
            dependencies {
                implementation(libs.junit)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        val mingwX64Test by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }

    mingwX64 {
        binaries {
            executable {
                baseName = "noteweaver-windows-native-smoke"
                entryPoint = "com.movtery.noteweaver.platform.windows.main"
            }
        }
        compilations.getByName("main") {
            cinterops.create("stbVorbis") {
                defFile = file("src/nativeInterop/cinterop/stb_vorbis.def")
                includeDirs(vendorDir.absolutePath, vendorBuild.get().asFile.absolutePath)
            }
            cinterops.create("waveOutDevices") {
                defFile = file("src/nativeInterop/cinterop/waveOutDevices.def")
                includeDirs(vendorDir.absolutePath)
            }
        }
    }
}

tasks.named<Test>("jvmTest") {
    useJUnit()
}

// 原生可执行需要 stb_vorbis 静态库与 Win32 multimedia 导入库
val nativeLinkerArgs = listOf(
    "-L${vendorBuild.get().asFile.absolutePath}",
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
    dependsOn(prepareStbVorbis)
    dependsOn(prepareWaveOutDevices)
}
tasks.named("cinteropStbVorbisMingwX64") {
    dependsOn(prepareStbVorbis)
    dependsOn(prepareWaveOutDevices)
}
tasks.named("cinteropWaveOutDevicesMingwX64") {
    dependsOn(prepareStbVorbis)
    dependsOn(prepareWaveOutDevices)
}

val jvmMainCompilation = kotlin.targets.getByName("jvm").compilations.getByName("main")
val windowsSmoke by tasks.registering(JavaExec::class) {
    description = "Runs the opt-in Windows backend smoke against a real sound device."
    group = "verification"
    mainClass.set("com.movtery.noteweaver.platform.windows.WindowsSmokeMainKt")
    classpath = files(jvmMainCompilation.output.allOutputs, jvmMainCompilation.runtimeDependencyFiles!!)
}

publishing {
    publications {
        withType<MavenPublication>().configureEach {
            artifactId = "noteweaver-$artifactId"
            pom {
                name.set("NoteWeaver Windows Platform")
                description.set(
                    "Windows audio backends for NoteWeaver: " +
                        "Java Sound with J-Ogg on JVM, waveOut with stb_vorbis on Kotlin/Native"
                )
                url.set("https://github.com/MovTery/noteweaver-lib")
                licenses {
                    license {
                        name.set("GPL-3.0-or-later")
                        url.set("https://github.com/MovTery/noteweaver-lib/blob/main/LICENSE")
                    }
                }
                developers {
                    developer {
                        id.set("MovTery")
                    }
                }
                scm {
                    url.set("https://github.com/MovTery/noteweaver-lib")
                    connection.set("scm:git:git://github.com/MovTery/noteweaver-lib.git")
                    developerConnection.set("scm:git:ssh://github.com/MovTery/noteweaver-lib.git")
                }
            }
        }
    }
}
