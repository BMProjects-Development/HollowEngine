plugins {
    kotlin("jvm")
}

repositories {
    mavenCentral()
}

val kotlinVersion: String by rootProject.properties

dependencies {
    compileOnly("org.jetbrains.kotlin:kotlin-compiler-embeddable:$kotlinVersion") {
        isTransitive = false
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        optIn.add("org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi")
    }
}
