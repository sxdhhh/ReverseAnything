pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        maven { setUrl("https://jitpack.io") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // libxposed 的 modern api / service 都发在 Maven Central，
        // 这个仓库是给旧版 de.robv api 兜底的（本项目不用，留着无害）。
        maven { setUrl("https://api.xposed.info/") }
    }
}

rootProject.name = "ReverseAnything"
include(":app")
