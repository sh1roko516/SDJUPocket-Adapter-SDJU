pluginManagement {
    repositories {
        mavenCentral()
        maven("https://maven.aliyun.com/repository/public")
    }
    resolutionStrategy.eachPlugin {
        if (requested.id.id == "org.jetbrains.kotlin.jvm") {
            useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20")
        }
    }
}

val revision = providers.gradleProperty("sdkRevision").get()
require(revision.matches(Regex("[0-9a-f]{40}")))
val localSdk = rootDir.resolve("build/sdk/$revision")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // The selected SDK contract can only come from the reviewed checkout.
        exclusiveContent {
            forRepository {
                maven {
                    name = "pinnedSdk"
                    url = localSdk.toURI()
                }
            }
            filter { includeModule("com.sh1roko.sdjupocket", "adapter-api") }
        }
        mavenCentral()
        maven("https://maven.aliyun.com/repository/public")
    }
}

rootProject.name = "SDJUPocket-Adapter-SDJU"
include(":json", ":notice", ":schedule", ":academic", ":epay", ":card", ":electricity", ":seats", ":map")
