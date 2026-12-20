plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // golden vectors live at the repository root, shared with the Python reference implementation
    systemProperty("dm32.vectors", rootProject.projectDir.resolve("../vectors").canonicalPath)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
