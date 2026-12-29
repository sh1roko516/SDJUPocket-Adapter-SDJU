import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") apply false
}

val sdkApi = providers.gradleProperty("adapterApiVersion").get()
val localRepository = layout.buildDirectory.dir("repository")

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")

    val module = name
    val usesJsonReader = module in setOf("academic", "epay", "map", "notice", "schedule")
    group = "com.sh1roko.sdjupocket.adapters"
    version = providers.gradleProperty("${module}Version").get()
    extensions.configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        withSourcesJar()
    }
    extensions.configure<KotlinJvmProjectExtension> {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }

    dependencies {
        // Android supplies org.json. JVM tests use the platform-independent implementation.
        add("compileOnly", "org.json:json:20240303")
        add("testImplementation", "org.json:json:20240303")
        add("testImplementation", "junit:junit:4.13.2")
        if (module != "json" && module != "epay") {
            val contracts = "com.sh1roko.sdjupocket:adapter-api:$sdkApi"
            add("compileOnly", contracts)
            add("testImplementation", contracts)
        }
        if (usesJsonReader) add("implementation", project(":json"))
    }

    extensions.configure<PublishingExtension> {
        publications {
            create<MavenPublication>("adapter") {
                artifactId = "sdju-$module"
                from(components["java"])
            }
        }
        repositories {
            maven {
                name = "localAdapter"
                url = localRepository.get().asFile.toURI()
            }
        }
    }

    tasks.withType<AbstractPublishToMaven>().configureEach {
        dependsOn("check")
    }
    // Keep an individual adapter's local Maven repository self-contained.
    if (usesJsonReader) tasks.named("publish") { dependsOn(":json:publish") }
}
