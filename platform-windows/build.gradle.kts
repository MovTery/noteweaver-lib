plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.j.ogg.vorbis)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

val windowsSmoke by tasks.registering(JavaExec::class) {
    description = "Runs the opt-in Windows backend smoke against a real sound device."
    group = "verification"
    mainClass.set("com.movtery.noteweaver.platform.windows.WindowsSmokeMainKt")
    classpath = sourceSets["main"].runtimeClasspath
}
