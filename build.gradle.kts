plugins {
    `maven-publish`
    id("hytale-mod") version "0.+"
}

group = "com.supremosan"
version = "0.1.0"
val javaVersion = 25

repositories {
    mavenCentral()
    maven("https://maven.hytale-modding.info/releases") {
        name = "HytaleModdingReleases"
    }
}

// Resolve required plugins for the development server's native mod loader.
// Keep this separate from the published component's compile-only dependencies.
val customInventoryDevRuntime by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    compileOnly("com.supremosan:CustomInventory:0.1.0")
    customInventoryDevRuntime("com.supremosan:CustomInventory:0.1.0")
    compileOnly(libs.jetbrains.annotations)
    compileOnly(libs.jspecify)
}

hytale {
    // uncomment if you want to add the Assets.zip file to your external libraries;
    // ⚠️ CAUTION, this file is very big and might make your IDE unresponsive for some time!
    //
    addAssetsDependency = true

    // Game channel to build against: "release" or "pre-release".
    //
    updateChannel = "release"
}

// hytale-mod 0.8.1 requires HytaleServer.aot.config beside the server; some builds ship none.
// Keep the real server jar and point the plugin at an empty stand-in for that file.
run {
    val gameServerDir = hytale.serverDir.get().asFile
    if (!gameServerDir.resolve("HytaleServer.aot.config").exists() && !gameServerDir.resolve("HytaleServer.aot").exists()) {
        val standIn = layout.buildDirectory.dir("aot-stand-in").get().asFile
        standIn.mkdirs()
        standIn.resolve("HytaleServer.aot.config").createNewFile()
        hytale.serverJar = gameServerDir.resolve("HytaleServer.jar")
        hytale.serverDir = standIn
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }

    withSourcesJar()
}

tasks.named<ProcessResources>("processResources") {
    var replaceProperties = mapOf(
        "plugin_group" to findProperty("plugin_group"),
        "plugin_maven_group" to project.group,
        "plugin_name" to project.name,
        "plugin_version" to project.version,
        "server_version" to findProperty("server_version"),

        "plugin_description" to findProperty("plugin_description"),
        "plugin_website" to findProperty("plugin_website"),

        "plugin_main_entrypoint" to findProperty("plugin_main_entrypoint"),
        "plugin_author" to findProperty("plugin_author")
    )

    filesMatching("manifest.json") {
        expand(replaceProperties)
    }

    inputs.properties(replaceProperties)
}

tasks.withType<Jar> {
    manifest {
        attributes["Specification-Title"] = rootProject.name
        attributes["Specification-Version"] = version
        attributes["Implementation-Title"] = project.name
        attributes["Implementation-Version"] =
            providers.environmentVariable("COMMIT_SHA_SHORT")
                .map { "${version}-${it}" }
                .getOrElse(version.toString())
    }
}

publishing {
    repositories {
        // This is where you put repositories that you want to publish to.
        // Do NOT put repositories for your dependencies here.
    }

    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}

// IDEA no longer automatically downloads sources/javadoc jars for dependencies, so we need to explicitly enable the behavior.
idea {
    module {
        isDownloadSources = true
        isDownloadJavadoc = true
    }
}

val syncAssets = tasks.register<Copy>("syncAssets") {
    group = "hytale"
    description = "Explicitly imports game-edited assets from Build back to Source."

    // Take from the temporary build folder (Where the game saved changes)
    from(layout.buildDirectory.dir("resources/main"))

    // Copy into your actual project source (Where your code lives)
    into("src/main/resources")

    // IMPORTANT: Protect the manifest template from being overwritten
    exclude("manifest.json")

    // If a file exists, overwrite it with the new version from the game
    duplicatesStrategy = DuplicatesStrategy.INCLUDE

    doLast {
        println("✅ Assets successfully synced from Game to Source Code!")
    }
}

val developmentModsDirectory = layout.buildDirectory.dir("dev-mods")
val prepareDevMods = tasks.register<Sync>("prepareDevMods") {
    group = "hytale"
    description = "Builds and stages both mod JARs for the development server."
    from(tasks.named<Jar>("jar"))
    from(customInventoryDevRuntime)
    // Sync only owns this generated directory, never the user's run/mods folder.
    into(developmentModsDirectory)
}

afterEvaluate {
    // Now Gradle will find it, because the plugin has finished working
    val targetTask = tasks.findByName("runServer") ?: tasks.findByName("server")

    if (targetTask is JavaExec) {
        targetTask.dependsOn(prepareDevMods)
        providers.gradleProperty("inventoryGestureTrace").orNull?.let {
            targetTask.systemProperty("custominventory.traceGestures", it)
        }
        // Both mods must use Hytale's dependency-aware classloaders. Mixing the
        // project's loose classes with a dependency JAR creates duplicate APIs.
        targetTask.classpath -= sourceSets.main.get().output
        targetTask.args("--mods", developmentModsDirectory.get().asFile.absolutePath)

        // hytale-mod 0.8.1 incorrectly selects the AOT configuration as a cache.
        // Retain any real .aot cache argument supplied by other plugin versions.
        targetTask.setJvmArgs(targetTask.jvmArgs.orEmpty().filterNot {
            it.startsWith("-XX:AOTCache=") && it.endsWith("HytaleServer.aot.config")
        })
    }

    if (targetTask != null && providers.gradleProperty("syncGameAssets").orNull == "true") {
        targetTask.finalizedBy(syncAssets)
        logger.lifecycle("✅ specific task '${targetTask.name}' hooked for auto-sync.")
    } else {
        logger.lifecycle("Asset copy-back disabled; use syncAssets explicitly or -PsyncGameAssets=true.")
    }
}
