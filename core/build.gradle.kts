import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

// Dependency-free test harness (plain main function) so the core logic can be
// verified with a single task: ./gradlew :core:coreCheck
val coreCheck by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Runs the CUTLY core logic test suite."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].output + configurations["runtimeClasspath"]
    mainClass.set("com.cutly.core.CoreTestKt")
}

tasks.named("check") {
    dependsOn(coreCheck)
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}
