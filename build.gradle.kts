plugins {
    `java-library`
}

group = "io.github.nirberko"
version = "0.1.0"
description = "JDBC driver for AmbitDB: use AmbitDB from DataGrip, DBeaver and other JDBC tools."

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    // Java 17 bytecode loads in DataGrip, DBeaver and most JDBC tools.
    options.release.set(17)
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Werror"))
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("**/version.properties") {
        expand("version" to project.version)
    }
}

tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "AmbitDB JDBC driver",
            "Implementation-Version" to project.version,
            "Automatic-Module-Name" to "io.github.nirberko.ambitdb.jdbc",
        )
    }
}

tasks.test {
    useJUnitPlatform()
    // The integration tests start a real server: set AMBITDB_BIN to the ambitdb binary.
    environment("AMBITDB_BIN", System.getenv("AMBITDB_BIN") ?: "")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
