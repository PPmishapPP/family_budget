// Зеркало Maven Central: GitHub Actions получает HTTP 429 от Maven Central
// из-за общих egress-IP. Зеркало Google отдаёт те же артефакты без лимита,
// а mavenCentral()/google() оставлены запасным путём.
//
// Строка продублирована в pluginManagement намеренно: этот блок вычисляется
// раньше остальных объявлений файла, поэтому val из него здесь не виден.
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
    }
}

rootProject.name = "FamilyBudget"
include(":app")
