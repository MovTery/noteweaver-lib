plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core"))
    implementation(libs.gson)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    exclude("**/*RealAssetsTest.class")
}

val realAssetsTest by tasks.registering(Test::class) {
    description = "Runs opt-in tests against a real Minecraft game directory."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    include("**/*RealAssetsTest.class")
    systemProperty(
        "noteweaver.minecraft.gameHome",
        providers.gradleProperty("noteweaver.minecraft.gameHome").orElse("").get()
    )
}
