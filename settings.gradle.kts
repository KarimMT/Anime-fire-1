// Google's mirror of Maven Central goes first: it avoids the "429 Too Many Requests" that
// repo.maven.apache.org returns to shared build machines. Gradle falls back to mavenCentral() if a file is missing.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

pluginManagement {
    repositories { google(); maven(url = "https://maven-central.storage-download.googleapis.com/maven2/"); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); maven(url = centralMirror); mavenCentral() }
}
rootProject.name = "AnimeFire"
include(":app")
