plugins {
    id("java")
    `maven-publish`
    signing
}

repositories {
    mavenCentral()
}

description = "Particle Effects for WorldSeed"

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
    withSourcesJar()
}

val minestomVersion = "2026.12.08a-26.4"

dependencies {
    // Minestom is provided by the host server; it also brings Gson and Adventure.
    compileOnly("net.minestom:minestom:$minestomVersion")

    testImplementation("net.minestom:minestom:$minestomVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.4")
}

tasks.jar {
    archiveBaseName.set("ParticleEmitter")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.test {
    useJUnitPlatform()
    // ./gradlew test -PparticlesExtra=/path/to/effects also parses and runs every effect in that folder.
    systemProperty("particles.extra", providers.gradleProperty("particlesExtra").getOrElse(""))
    inputs.property("particlesExtra", providers.gradleProperty("particlesExtra").getOrElse(""))
}

// Runnable demo server: ./gradlew runDemo -Pport=25572
tasks.register<JavaExec>("runDemo") {
    group = "application"
    description = "Starts the particle demo server (Minestom, offline mode)."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("Demo")
    workingDir = projectDir
    args = listOf((project.findProperty("port") ?: "25565").toString()) +
            (project.findProperty("fx")?.toString()?.split(",") ?: emptyList())
    standardInput = System.`in`
}

publishing {
    publications.create<MavenPublication>("maven") {
        groupId = "net.worldseed.particleemitter"
        artifactId = "ParticleEmitter"
        version = "2.0.0"

        from(components["java"])
    }

    repositories {
        maven {
            name = "AtlasEngine"
            url = uri("https://reposilite.atlasengine.ca/public")
            credentials(PasswordCredentials::class)
            authentication {
                create<BasicAuthentication>("basic")
            }
        }
    }
}
