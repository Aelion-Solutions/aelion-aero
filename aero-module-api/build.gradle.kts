plugins {
    `java-library`
    `maven-publish`
}

description = "API for Aero modules (no Minecraft deps)"

java {
    withJavadocJar()
}

dependencies {
    api(project(":aero-api"))

    testImplementation(platform("org.junit:junit-bom:5.14.5"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
}

tasks.withType<Javadoc>().configureEach {
    options {
        this as StandardJavadocDocletOptions
        encoding = "UTF-8"
        charSet = "UTF-8"
        memberLevel = JavadocMemberLevel.PUBLIC
        windowTitle = "Aelion Aero Module API"
        docTitle = "Aelion Aero Module API"
        addBooleanOption("Xdoclint:all,-missing", true)
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "aero-module-api"
            pom {
                name.set("Aelion Aero Module API")
                description.set(project.description)
                url.set("https://github.com/Aelion-Solutions/aelion-aero")
                licenses {
                    license {
                        name.set("Proprietary")
                    }
                }
                developers {
                    developer {
                        organization.set("Aelion Solutions")
                    }
                }
                scm {
                    url.set("https://github.com/Aelion-Solutions/aelion-aero")
                    connection.set("scm:git:https://github.com/Aelion-Solutions/aelion-aero.git")
                }
            }
        }
    }
    repositories {
        val ghToken = (findProperty("gpr.key") as String?)
            ?: System.getenv("GITHUB_TOKEN")
            ?: ""
        if (ghToken.isNotBlank()) {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/Aelion-Solutions/aelion-aero")
                credentials {
                    username = (findProperty("gpr.user") as String?)
                        ?: System.getenv("GITHUB_ACTOR")
                        ?: "github-actions"
                    password = ghToken
                }
            }
        }
        val mvnUser = (findProperty("aelionMaven.user") as String?)
            ?: (findProperty("aelion.maven.user") as String?)
            ?: System.getenv("MVN_USER")
            ?: ""
        val mvnToken = (findProperty("aelionMaven.token") as String?)
            ?: (findProperty("aelion.maven.token") as String?)
            ?: (findProperty("aelion.maven.password") as String?)
            ?: System.getenv("MVN_TOKEN")
            ?: ""
        if (mvnUser.isNotBlank() && mvnToken.isNotBlank()) {
            maven {
                name = "AelionMaven"
                val repo = if (project.version.toString().endsWith("-SNAPSHOT")) "snapshots" else "releases"
                url = uri("https://maven.aelion.solutions/$repo")
                credentials {
                    username = mvnUser
                    password = mvnToken
                }
            }
        }
    }
}
