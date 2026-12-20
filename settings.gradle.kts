pluginManagement {
    if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
        repositories {
            // Maven Central can rate-limit shared GitHub-hosted runners.
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
            gradlePluginPortal {
                content {
                    // Resolve this dynamic plugin dependency at the mirror to avoid a redirect to Maven Central.
                    excludeModule("org.apache.commons", "commons-lang3")
                }
            }
        }
    }
}

rootProject.name = "fitness_manager"
