plugins {
    `java-library`
}

dependencies {
    api(project(":aero-api"))
    api("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    api("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.23.1")
    api("com.squareup.okhttp3:okhttp:4.12.1")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.5")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
}

tasks.test {
    useJUnitPlatform()
}
