import org.gradle.api.publish.maven.MavenPublication

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    `maven-publish`
}

kotlin {
    jvm()
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            api(libs.kotlinx.serialization.json)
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
    exclude("**/*RealAssetsTest.class")
}

publishing {
    publications {
        withType<MavenPublication>().configureEach {
            artifactId = "noteweaver-$artifactId"
            pom {
                name.set("NoteWeaver Minecraft Provider")
                description.set("Minecraft assets sound resolution provider for NoteWeaver")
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

val testCompilation = kotlin.targets.getByName("jvm").compilations.getByName("test")
val realAssetsTest by tasks.registering(Test::class) {
    description = "Runs opt-in tests against a real Minecraft game directory."
    group = "verification"
    dependsOn(tasks.named("jvmTestClasses"))
    testClassesDirs = testCompilation.output.classesDirs!!
    classpath = testCompilation.runtimeDependencyFiles!!
    include("**/*RealAssetsTest.class")
    systemProperty(
        "noteweaver.minecraft.gameHome",
        providers.gradleProperty("noteweaver.minecraft.gameHome").orElse("").get()
    )
}
