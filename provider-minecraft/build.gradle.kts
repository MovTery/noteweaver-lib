plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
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
