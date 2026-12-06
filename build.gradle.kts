import java.io.File

plugins {
    application
}

group = "dev.burmalda"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("io.github.cdimascio:dotenv-java:3.2.0")
    implementation("org.mnode.ical4j:ical4j:4.5.0")
    implementation("com.google.auth:google-auth-library-oauth2-http:1.58.0")
    implementation(platform("io.opentelemetry:opentelemetry-bom:1.68.0"))
    implementation("io.opentelemetry:opentelemetry-sdk")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")
    runtimeOnly("org.postgresql:postgresql:42.7.15")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass.set("dev.burmalda.Main")
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}

// One Compose file owns container definitions. These tasks only start that stack.
val dockerExecutable = providers.environmentVariable("BURMALDA_DOCKER_EXECUTABLE").orElse("docker")
// Docker Desktop also starts credential helpers from its bin directory.
val pathVariable = System.getenv().keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
val dockerPath = dockerExecutable.map { executable ->
    listOfNotNull(File(executable).parent, System.getenv(pathVariable)).joinToString(File.pathSeparator)
}
val composeArguments = listOf("compose", "--env-file", ".env", "--env-file", "infra/gateway.env", "-f", "infra/compose.yml")

val buildSandboxImage by tasks.registering(Exec::class) {
    group = "application"
    description = "Build the command sandbox image described in the shared Compose file."
    workingDir(rootDir)
    environment(pathVariable, dockerPath.get())
    doFirst {
        require(file(".env").isFile && file("infra/gateway.env").isFile) {
            "Copy .env.example to .env and infra/gateway.env.example to infra/gateway.env; fill the database and infrastructure secrets."
        }
    }
    commandLine(
        listOf(dockerExecutable.get()) + composeArguments +
                listOf("--profile", "build", "build", "sandbox-image")
    )
}

val infraUp by tasks.registering(Exec::class) {
    group = "application"
    description = "Start PostgreSQL, LiteLLM and Jaeger; wait for database and gateway readiness."
    dependsOn(buildSandboxImage)
    workingDir(rootDir)
    environment(pathVariable, dockerPath.get())
    commandLine(
        listOf(dockerExecutable.get()) + composeArguments +
                listOf("up", "--detach", "--wait")
    )
}

tasks.named<JavaExec>("run") {
    dependsOn(infraUp)
    standardInput = System.`in`
}

tasks.test {
    useJUnitPlatform()
    val dockerTests = providers.environmentVariable("BURMALDA_DOCKER_TESTS").orElse("false")
    val databaseTests = providers.environmentVariable("BURMALDA_DB_TESTS").orElse("false")
    environment("BURMALDA_DOCKER_TESTS", dockerTests.get())
    environment("BURMALDA_DB_TESTS", databaseTests.get())
    inputs.property("dockerTests", dockerTests)
    inputs.property("databaseTests", databaseTests)
    if (dockerTests.get() == "true" || databaseTests.get() == "true") outputs.upToDateWhen { false }
}
