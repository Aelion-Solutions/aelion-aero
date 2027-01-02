dependencies {
    // BungeeCord itself and not Waterfall, whose API has methods that BungeeCord lacks.
    compileOnly("net.md-5:bungeecord-api:1.21-R0.4") {
        exclude(group = "com.mojang")
    }
    implementation(project(":aero-common"))
    implementation(project(":aero-module-api-bungee"))

    testImplementation("net.md-5:bungeecord-api:1.21-R0.4") {
        exclude(group = "com.mojang")
    }
    testImplementation(platform("org.junit:junit-bom:5.14.5"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    filesMatching("bungee.yml") {
        expand(props)
    }
}

tasks.jar {
    dependsOn(configurations.runtimeClasspath)
    dependsOn(":aero-common:jar")
    archiveFileName.set("aero-bungee-${project.version}.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from({
        configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) }
    })
}
