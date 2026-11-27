plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    jvm()
    mingwX64 {
        binaries {
            executable {
                baseName = "noteweaver-native-smoke"
                entryPoint = "com.movtery.noteweaver.nativeSmoke.main"
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.okio)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        val jvmTest by getting {
            dependencies {
                implementation(libs.junit)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

tasks.named<Test>("jvmTest") {
    useJUnit()
}
