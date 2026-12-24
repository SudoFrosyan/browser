// Maven Central с машин GitHub часто отвечает 429, поэтому сначала идём в его зеркало у Google.
pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(centralMirror)
        mavenCentral()
    }
}

rootProject.name = "Ladybird"
