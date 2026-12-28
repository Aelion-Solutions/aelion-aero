plugins {
    `java-library`
}

dependencies {
    api(project(":aero-api"))
    api(project(":aero-module-api"))
    api("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    api("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.23.1")
    api("com.squareup.okhttp3:okhttp:5.5.1")

    testImplementation(platform("org.junit:junit-bom:5.14.5"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
}

val generateVersion = tasks.register<Copy>("generateVersion") {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    from("src/main/templates")
    into(layout.buildDirectory.dir("generated/sources/version"))
    expand(props)
}

sourceSets.main {
    java.srcDir(generateVersion)
}

tasks.test {
    useJUnitPlatform()
}
