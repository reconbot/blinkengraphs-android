pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        // Maven Central limits downloads of Robolectric's large jars by IP address, which CI runners share
        // (https://central.sonatype.org/faq/429-error/). This is Google's mirror of it.
        exclusiveContent {
            forRepository { maven("https://maven-central.storage-download.googleapis.com/maven2/") }
            filter { includeGroup("org.robolectric") }
        }
        mavenCentral()
    }
}
rootProject.name = "blinkengraphs-android"
include(":core", ":lookups", ":app")
