plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.geographiclib)
    implementation(libs.protobuf.javalite)
    testImplementation(libs.kotlinx.coroutines.test)
    api(project(":core:model"))
    testImplementation(libs.junit)
}
