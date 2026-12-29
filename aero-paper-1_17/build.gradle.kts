plugins {
    id("com.gradleup.shadow")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.17.1-R0.1-SNAPSHOT")
    implementation(project(":aero-bukkit-shared"))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(16)
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.jar {
    archiveClassifier.set("plain")
}

tasks.shadowJar {
    archiveFileName.set("aero-paper-1_17-${project.version}.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    // Servers before 1.19.3 have an older SnakeYAML, which would win over the one in this JAR.
    relocate("org.yaml.snakeyaml", "com.aelion.aero.libs.snakeyaml")
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
