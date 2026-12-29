plugins {
    java
    id("com.gradleup.shadow") version "8.3.10" apply false
}

fun sanitizedVersion(raw: String): String = raw.substringBefore('#').trim()

fun resolveAutoVersion(fallbackRaw: String): String {
    val fallback = sanitizedVersion(fallbackRaw)
    if (gradle.startParameter.projectProperties.containsKey("version")) {
        return fallback
    }
    val envOverride = providers.environmentVariable("AELION_VERSION").orNull?.trim()
    if (!envOverride.isNullOrEmpty()) {
        return envOverride
    }
    val majorMinor = Regex("^v?(\\d+\\.\\d+)").find(fallback)?.groupValues?.get(1) ?: return fallback
    fun git(vararg args: String): String? = runCatching {
        providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }
    val shallow = git("rev-parse", "--is-shallow-repository") ?: return fallback
    if (shallow == "true") {
        return fallback
    }
    val baseTag = "v$majorMinor.0"
    val hasBase = runCatching {
        providers.exec {
            commandLine("git", "rev-parse", "--verify", "--quiet", "refs/tags/$baseTag")
            isIgnoreExitValue = true
        }.result.get().exitValue == 0
    }.getOrDefault(false)
    val count = if (hasBase) git("rev-list", "--count", "$baseTag..HEAD") else git("rev-list", "--count", "HEAD")
    return if (count != null && count.all(Char::isDigit)) "$majorMinor.$count" else fallback
}

val resolvedVersion = resolveAutoVersion(providers.gradleProperty("version").get())

allprojects {
    group = providers.gradleProperty("group").get()
    version = resolvedVersion
    description = providers.gradleProperty("description").orNull
}

subprojects {
    apply(plugin = "java")

    java {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
        withSourcesJar()
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        // Modules override via their own build.gradle.kts (8 / 16 / 21).
        options.release.set(21)
    }

    tasks.withType<Jar>().configureEach {
        archiveBaseName.set(project.name)
    }
}
