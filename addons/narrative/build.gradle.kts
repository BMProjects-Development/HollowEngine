base {
    archivesName.set("HollowEngineNarrative")
}

repositories {
    exclusiveContent {
        forRepository { maven("https://maven.ftb.dev/releases") }
        filter { includeGroup("dev.ftb.mods") }
    }
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter {
            includeModule("maven.modrinth", "open-parties-and-claims")
            includeModule("maven.modrinth", "forge-config-api-port")
        }
    }
}

dependencies {
    listOf(
        "dev.ftb.mods:ftb-teams-fabric:2101.1.12",
        "dev.architectury:architectury-fabric:${rootProject.property("architecturyApiVersion")}",
        "maven.modrinth:open-parties-and-claims:fabric-1.21.1-0.34.1",
        "maven.modrinth:forge-config-api-port:v21.1.6-1.21.1-Fabric",
    ).forEach { api -> add("modCompileOnly", api) { isTransitive = false } }

    compileOnly(project(path = ":bridge", configuration = "namedElements")) { isTransitive = false }
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    val serializationVersion = rootProject.property("serializationVersion") as String
    add("testImplementation", "org.jetbrains.kotlinx:kotlinx-serialization-core:$serializationVersion")
    add("testImplementation", "org.jetbrains.kotlinx:kotlinx-serialization-json:$serializationVersion")

    val kotlinVersion = rootProject.property("kotlinVersion") as String
    val classGraph = "io.github.classgraph:classgraph:4.8.173"
    compileOnly("org.jetbrains.kotlin:kotlin-reflect:$kotlinVersion")
    compileOnly(classGraph)
    testImplementation("org.jetbrains.kotlin:kotlin-reflect:$kotlinVersion")
    testImplementation(classGraph)
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }

extra["resourcePackage"] = "ru.hollowhorizon.hollowengine.addons.narrative.generated"
extra["langModId"] = "hollowengine-narrative"
apply(from = rootProject.file("gradle/lang-merge.gradle"))

tasks.named<ProcessResources>("processResources") {
    dependsOn("mergeLang")
    from(layout.buildDirectory.dir("generated/lang"))
}

apply(from = rootProject.file("gradle/assets-generator.gradle"))

extensions.getByType<SourceSetContainer>().named("main") {
    java.srcDir(layout.buildDirectory.dir("generated/sources/lang/kotlin"))
    java.srcDir(layout.buildDirectory.dir("generated/sources/assets/kotlin"))
}

tasks.named("compileKotlin") {
    dependsOn("generateLang", "generateAssets")
}
tasks.named("compileJava") {
    dependsOn("generateLang", "generateAssets")
}
