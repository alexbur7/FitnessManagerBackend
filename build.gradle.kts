
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktor)
    alias(libs.plugins.kotlin.plugin.serialization)
}

group = "ru.alexbur.backend"
version = "0.0.1"

application {
    mainClass.set("io.ktor.server.netty.EngineMain")

    val isDevelopment: Boolean = project.ext.has("development")
    applicationDefaultJvmArgs = listOf("-Dio.ktor.development=$isDevelopment")
}

repositories {
    if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    }
    mavenCentral()
    maven("https://maven.pkg.jetbrains.space/public/p/ktor/eap")
}

val ktlintClasspath by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    ktlintClasspath(libs.ktlint.cli)
    implementation(libs.angus.mail)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.request.validation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.postgresql)
    implementation(libs.h2)
    implementation(libs.hikaricp)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.swagger)
    implementation(libs.ktor.server.openapi)
    implementation(libs.ktor.server.auth.jwt)
    implementation(libs.ktor.server.netty)
    implementation(libs.logback.classic)
    implementation(libs.ktor.server.config.yaml)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.kotlin.test.junit)
}

tasks.test {
    val postgresIntegration = !System.getenv("FM_TEST_JDBC").isNullOrBlank()
    inputs.property("postgresIntegration", postgresIntegration)
    if (postgresIntegration) outputs.upToDateWhen { false }
}

val ktlintPatterns =
    listOf(
        "*.kt",
        "*.kts",
        "**/*.kt",
        "**/*.kts",
        "!{build,.gradle,generated}/**",
        "!**/{build,.gradle,generated}/**",
    )

tasks.register<JavaExec>("ktlintCheck") {
    group = "verification"
    description = "Checks Kotlin and Kotlin script style with ktlint."
    classpath = ktlintClasspath
    mainClass.set("com.pinterest.ktlint.Main")
    workingDir = rootDir
    args(ktlintPatterns)
}

tasks.register<JavaExec>("ktlintFormat") {
    group = "formatting"
    description = "Formats Kotlin and Kotlin scripts with ktlint."
    classpath = ktlintClasspath
    mainClass.set("com.pinterest.ktlint.Main")
    workingDir = rootDir
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    args("-F")
    args(ktlintPatterns)
}
