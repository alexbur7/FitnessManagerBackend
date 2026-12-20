pluginManagement {
    if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
        repositories {
            // Maven Central can rate-limit shared GitHub-hosted runners.
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
            gradlePluginPortal()
        }
    }
}

rootProject.name = "fitness_manager"
