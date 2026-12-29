import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

group = "com.sh1roko.sdjupocket.adapters"
version = providers.gradleProperty("noticeVersion").get()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}

kotlin {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

dependencies {
    val apiVersion = providers.gradleProperty("adapterApiVersion").get()
    val contracts = "com.sh1roko.sdjupocket:adapter-api:$apiVersion"
    compileOnly(contracts)
    testImplementation(contracts)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Android supplies org.json. Use the JVM implementation only for local tests.
    compileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<AbstractPublishToMaven>().configureEach {
    dependsOn(tasks.check)
}

publishing {
    publications {
        create<MavenPublication>("sdjuNotice") {
            artifactId = "sdju-notice"
            from(components["java"])
        }
    }
    repositories {
        maven {
            name = "localAdapter"
            url = layout.buildDirectory.dir("repository").get().asFile.toURI()
        }
    }
}
