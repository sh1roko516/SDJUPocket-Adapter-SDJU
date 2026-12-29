dependencies {
    // SdjuCardSource exposes EpayTransaction in its constructor.
    api(project(":epay"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0")
}

tasks.named("publish") { dependsOn(":epay:publish") }
