import java.security.MessageDigest

abstract class EmbedRuntimeJar : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val runtime: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notice: RegularFileProperty

    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    @TaskAction
    fun embed() {
        val directory = destination.dir("META-INF/hollowengine/runtime").get().asFile
        directory.mkdirs()
        val jar = directory.resolve("HollowEngineRuntime.jar")
        runtime.singleFile.copyTo(jar, overwrite = true)
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(jar.readBytes())
            .joinToString("") { "%02x".format(it) }
        directory.resolve("HollowEngineRuntime.sha256").writeText(sha256)
        notice.get().asFile.copyTo(directory.resolve("README.MD"), overwrite = true)
    }
}

tasks.register<EmbedRuntimeJar>("embedRuntimeJar") {
    group = "build"
    description = "Embeds the isolated runtime jar into bootstrap resources."
    runtime.from(configurations.named("embeddedRuntime"))
    notice.set(rootProject.layout.projectDirectory.file("bootstrap/runtime-payload/README.MD"))
    destination.set(layout.buildDirectory.dir("generated/embedded-runtime"))
}
