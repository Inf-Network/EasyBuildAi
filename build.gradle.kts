plugins {
    kotlin("jvm") version "2.3.10"
    id("com.gradleup.shadow") version "8.3.6"
    id("xyz.jpenilla.run-paper") version "3.0.2"
}

group = "cn.infnetwork"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/") {
        content { includeGroup("org.spigotmc") }
    }
    maven("https://libraries.minecraft.net") {
        content { includeGroup("com.mojang") }
    }
    maven("https://maven.enginehub.org/repo/") {
        content {
            includeGroupAndSubgroups("com.sk89q.worldedit")
            includeGroupAndSubgroups("org.enginehub")
        }
    }
    maven("https://jitpack.io") {
        content { includeGroup("com.github.zrll12") }
    }
}

dependencies {
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    compileOnly("org.spigotmc:spigot-api:1.21.11-R0.1-SNAPSHOT")
    compileOnly("com.sk89q.worldedit:worldedit-bukkit:7.4.2")
    implementation("com.github.zrll12:CommandSystem:1.0")
    implementation(kotlin("stdlib"))
    implementation(kotlin("reflect"))
    implementation("com.mojang:brigadier:1.0.18")
}

kotlin {
    jvmToolchain(21)
    compilerOptions { allWarningsAsErrors.set(true) }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.processResources {
    filteringCharset = "UTF-8"
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("plugin.yml") { expand("version" to pluginVersion) }
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.jar { archiveClassifier.set("plain") }

tasks.shadowJar {
    archiveClassifier.set("")
    mergeServiceFiles()
    relocate("cc.vastsea.zrll.commandSystem", "cn.infnetwork.easybuildai.lib.commandSystem")
    relocate("com.mojang.brigadier", "cn.infnetwork.easybuildai.lib.brigadier")
}

tasks.build { dependsOn(tasks.shadowJar) }

tasks.runServer {
    javaLauncher = javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
    minecraftVersion("1.21.11")
    jvmArgs("-Xms2G", "-Xmx2G")
}

tasks.register<Exec>("pairingIntegration") {
    group = "verification"
    description = "Run the TypeScript MCP against the packaged Kotlin pairing service (build mcp first)."
    dependsOn(tasks.shadowJar)
    val pluginJar = tasks.shadowJar.flatMap { it.archiveFile }
    val classpath = configurations.compileClasspath
    val launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    doFirst {
        environment("JAVA_HOME", launcher.get().metadata.installationPath.asFile.absolutePath)
        commandLine("node", "mcp/test/pairing.mjs", pluginJar.get().asFile.absolutePath, classpath.get().asPath)
    }
}

tasks.test { useJUnitPlatform() }

// Public Java-only API; consumers use compileOnly and depend: [EasyBuildAi].
val apiJar by tasks.registering(Jar::class) {
    archiveClassifier.set("api")
    from(sourceSets.main.get().output) { include("cn/infnetwork/easybuildai/api/**") }
    dependsOn(tasks.classes)
}
tasks.assemble { dependsOn(apiJar) }
