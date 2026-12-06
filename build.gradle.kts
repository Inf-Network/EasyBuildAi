plugins {
    kotlin("jvm") version "2.3.10"
    id("com.gradleup.shadow") version "8.3.6"
    id("xyz.jpenilla.run-paper") version "3.0.2"
}

group = "cn.infnetwork"
version = "1.1.1"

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
    testImplementation("org.spigotmc:spigot-api:1.21.11-R0.1-SNAPSHOT")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    compileOnly("org.spigotmc:spigot-api:1.21.11-R0.1-SNAPSHOT")
    compileOnly("com.sk89q.worldedit:worldedit-bukkit:7.4.2")
    implementation("com.github.zrll12:CommandSystem:1.0")
    implementation("org.jetbrains.exposed:exposed-core:0.58.0")
    implementation("org.jetbrains.exposed:exposed-jdbc:0.58.0")
    implementation("org.jetbrains.exposed:exposed-dao:0.58.0")
    implementation("org.postgresql:postgresql:42.7.7")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("io.undertow:undertow-core:2.3.27.Final")
    implementation("com.github.luben:zstd-jni:1.5.7-26")
    implementation("net.kyori:adventure-nbt:4.26.1")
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
    relocate("com.google.gson", "cn.infnetwork.easybuildai.lib.gson")
    relocate("io.undertow", "cn.infnetwork.easybuildai.lib.undertow")
    relocate("org.xnio", "cn.infnetwork.easybuildai.lib.xnio")
    relocate("org.jboss.logging", "cn.infnetwork.easybuildai.lib.jboss.logging")
    relocate("org.jboss.threads", "cn.infnetwork.easybuildai.lib.jboss.threads")
    relocate("org.wildfly", "cn.infnetwork.easybuildai.lib.wildfly")
    relocate("com.mojang.brigadier", "cn.infnetwork.easybuildai.lib.brigadier")
    relocate("net.kyori.adventure.nbt", "cn.infnetwork.easybuildai.lib.nbt")
    relocate("net.kyori.examination", "cn.infnetwork.easybuildai.lib.examination")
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

tasks.register<Test>("postgresIntegration") {
    group = "verification"
    description = "Exercise Exposed transactions against EBAI_TEST_PG_URL (isolated database, ebai_test user)."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter { includeTestsMatching("*PostgresDatabaseTest") }
    doFirst { require(!System.getenv("EBAI_TEST_PG_URL").isNullOrBlank()) { "Set EBAI_TEST_PG_URL to an isolated test database" } }
}

tasks.register<Exec>("constructionIntegration") {
    group = "verification"
    description = "Run actual MCP stdio against signed HTTP, PostgreSQL and a simulated world gateway."
    dependsOn(tasks.shadowJar)
    val jar = tasks.shadowJar.flatMap { it.archiveFile }
    val classpath = configurations.compileClasspath
    val launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    doFirst {
        require(!System.getenv("EBAI_TEST_PG_URL").isNullOrBlank()) { "Set EBAI_TEST_PG_URL" }
        environment("JAVA_HOME", launcher.get().metadata.installationPath.asFile.absolutePath)
        commandLine("node", "mcp/test/construction.mjs", jar.get().asFile.absolutePath, classpath.get().asPath)
    }
}
