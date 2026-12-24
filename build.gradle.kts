plugins {
    id("java")
    `maven-publish`
}

repositories {
    mavenCentral()
}

description = "Particle Effects for WorldSeed"

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
    withSourcesJar()
}

val minestomVersion = "2026.12.17a-26.4.1"

dependencies {
    // Minestom is provided by the host server; it also brings Gson and Adventure.
    compileOnly("net.minestom:minestom:$minestomVersion")

    testImplementation("net.minestom:minestom:$minestomVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.test {
    useJUnitPlatform()
    // ./gradlew test -PparticlesExtra=/path/to/effects also parses and runs every effect in that folder.
    systemProperty("particles.extra", providers.gradleProperty("particlesExtra").getOrElse(""))
}

// ./gradlew runDemo [-Pport=25565] [-Pfx=/dir/with/effects,/another]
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

// ./gradlew benchmark: packets, bytes and server time of a big battle, and how true the client's picture is.
tasks.register<JavaExec>("benchmark") {
    group = "verification"
    description = "Measures the text display backend under load."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("net.worldseed.particleemitter.ParticleBenchmark")
}

publishing {
    publications.create<MavenPublication>("maven") {
        groupId = "net.worldseed.particleemitter"
        artifactId = "ParticleEmitter"
        version = "2.1.0"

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
