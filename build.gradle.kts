plugins {
    id("java-library")
    id("xyz.jpenilla.run-paper") version "3.1.0"
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.21"
    id("com.gradleup.shadow") version "9.6.1"
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    gradlePluginPortal()
    maven { url = uri("https://repo.codemc.io/repository/maven-releases/") }
    maven { url = uri("https://repo.codemc.io/repository/maven-snapshots/") }
    maven("https://repo.helpch.at/releases")
    maven("https://repo.viaversion.com")
}

sourceSets.main {
    java.setSrcDirs(file("src").listFiles().orEmpty()
        .filter { it.isDirectory && (it.name == "common" || it.name.startsWith("v")) }
        .sortedBy { it.name }
        .map { it.resolve("java") })
}

val packetCompat = sourceSets.create("packetCompat") {
    java.srcDir("tools/packet-compat/src/main/java")
}

interface PacketArchives {
    @get:Inject val archives: ArchiveOperations
}

val packetSupport = configurations.create("packetSupport") {
    isTransitive = false
    isCanBeConsumed = false
}

dependencies {
    implementation(project(":floriumac-api"))
    paperweight.paperDevBundle("${providers.gradleProperty("paperVersion").getOrElse("1.21")}-R0.1-SNAPSHOT")
    implementation("com.github.retrooper:packetevents-spigot:2.15.1")
    implementation("net.kyori:adventure-nbt:4.26.1")
    add(packetSupport.name, "net.kyori:adventure-api:4.26.1")
    add(packetSupport.name, "net.kyori:examination-api:1.3.0")
    add(packetSupport.name, "net.kyori:examination-string:1.3.0")
    implementation("com.google.code.gson:gson:2.14.0")

    compileOnly("me.clip:placeholderapi:2.12.2")

    implementation("org.java-websocket:Java-WebSocket:1.6.0")

    compileOnly("com.viaversion:viaversion-api:5.12.1")

    compileOnly("org.projectlombok:lombok:1.18.46")
    annotationProcessor("org.projectlombok:lombok:1.18.46")
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.1")
    // Paper 1.21.11 provides this driver in the server runtime.
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.1")
    add(packetCompat.implementationConfigurationName, "org.ow2.asm:asm:9.8")
    add(packetCompat.implementationConfigurationName, "org.ow2.asm:asm-tree:9.8")
}

tasks.shadowJar {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    archiveFileName.set("floriumac-core.jar")
    relocate("com.github.retrooper", "floriumac.shade.com_packetevents")
    relocate("io.github.retrooper", "floriumac.shade.io_packetevents")
    // Keep PacketEvents and NBT self-contained without replacing Paper's Component API.
    val archives = objects.newInstance<PacketArchives>().archives
    from(packetSupport.elements.map { jars -> jars.map { archives.zipTree(it.asFile) } }) {
        include("net/kyori/adventure/util/TriState*.class", "net/kyori/examination/**")
    }
    relocate("net.kyori.adventure.util.TriState", "floriumac.shade.adventure.util.TriState")
    relocate("net.kyori.examination", "floriumac.shade.examination")
    relocate("net.kyori.adventure.nbt", "floriumac.shade.adventure.nbt") {
        // BinaryTagHolder belongs to Adventure API and crosses Component signatures.
        exclude("net.kyori.adventure.nbt.api.**")
    }
    // Minecraft may provide Gson 2.8.x, which cannot deserialize Java records.
    relocate("com.google.gson", "floriumac.shade.gson")
    // Bukkit's Component signatures must use the Adventure supplied by Paper.
    dependencies { exclude(dependency("net.kyori:(?!adventure-nbt).*:.*")) }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

tasks.test {
    useJUnitPlatform()
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

paperweight.reobfArtifactConfiguration =
    io.papermc.paperweight.userdev.ReobfArtifactConfiguration.MOJANG_PRODUCTION

tasks {
    runServer {
        minecraftVersion("1.21.11")
        jvmArgs("-Xms2G", "-Xmx2G")
    }

    processResources {
        val props = mapOf("version" to version)
        filesMatching("plugin.yml") {
            expand(props)
        }
    }
}

abstract class BuildFloriumCore : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val core: RegularFileProperty

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun exportCore() {
        val target = outputJar.get().asFile
        core.get().asFile.copyTo(target, overwrite = true)
        logger.lifecycle("Florium core: $target")
    }
}

tasks.register<BuildFloriumCore>("buildCore") {
    group = "build"
    description = "Build the current core for SaaS. Optional -Pbranch=beta"
    core.set(tasks.shadowJar.flatMap { it.archiveFile })
    val filename = providers.gradleProperty("branch").orElse("main").map { raw ->
        val branch = raw.trim()
        if (branch.isEmpty() || branch.equals("main", ignoreCase = true)) "floriumac-core.jar"
        else {
            require(branch.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))) { "Invalid Florium branch" }
            "florium-core-$branch.jar"
        }
    }
    outputJar.set(layout.buildDirectory.dir("release").flatMap { dir -> filename.map { dir.file(it) } })
}
