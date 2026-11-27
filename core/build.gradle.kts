import org.gradle.api.publish.maven.MavenPublication

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    `maven-publish`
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

publishing {
    publications {
        withType<MavenPublication>().configureEach {
            artifactId = "noteweaver-$artifactId"
            pom {
                name.set("NoteWeaver Core")
                description.set("Note Block Studio playback core: parsing, timeline, mixer, effects and controllers")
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
