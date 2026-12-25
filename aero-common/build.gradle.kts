plugins {
    `java-library`
}

dependencies {
    api(project(":aero-api"))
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

tasks.test {
    useJUnitPlatform()
}
