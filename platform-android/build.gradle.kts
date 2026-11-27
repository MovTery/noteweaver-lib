import org.gradle.api.publish.maven.MavenPublication
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "com.movtery.noteweaver.platform.android"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    api(libs.androidx.lifecycle.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

afterEvaluate {
    publishing {
        publications {
            register<MavenPublication>("release") {
                from(components["release"])
                artifactId = "noteweaver-android"
                pom {
                    name.set("NoteWeaver Android Platform")
                    description.set(
                        "AudioTrack and MediaCodec backends with Activity lifecycle support for NoteWeaver"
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
}
