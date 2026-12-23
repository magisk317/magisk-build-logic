import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
    `maven-publish`
}

// Artifact-first Wave 0 (canonical/ci-release/artifact-first-kit-rollout-2026-12.md):
// publish the convention plugins to this project's GitLab Maven package
// registry so consumers stop carrying build-logic as a gitlink includedBuild.
// Releases come from v<semver> tags; each main push publishes a unique
// <base>-dev.<pipeline> version so the registry never accepts an overwrite.
// Local/dev builds keep 0.0.0-local and can publishToMavenLocal for smoke tests.
group = "io.github.magisk317.build"
version = providers.gradleProperty("publishVersion")
    .orElse(providers.environmentVariable("MAGISK_PUBLISH_VERSION"))
    .getOrElse("0.0.0-local")

val libsCatalog = extensions.getByType<org.gradle.api.artifacts.VersionCatalogsExtension>().named("libs")

fun catalogVersion(name: String): String {
    return libsCatalog.findVersion(name)
        .orElseThrow { IllegalArgumentException("Version '$name' not found in consumer libs catalog") }
        .requiredVersion
}

val agpVersion = catalogVersion("agp")
val kotlinVersion = catalogVersion("kotlin")
val kspVersion = catalogVersion("ksp")
val buildLogicBytecodeVersion = catalogVersion("javaBytecode")
// The shared catalog emits 27 for consumers (Java 27), but this included build
// is compiled by Gradle's embedded kotlin-dsl compiler, whose JvmTarget enum
// still caps at 26 - JvmTarget.fromTarget("27") fails configuration for
// every consumer pinned at a catalog with javaBytecode=27. build-logic classes
// only ever load on the build JVM, so compile them at the highest target the
// embedded compiler understands and leave the consumer-facing key authoritative
// for module compilation. Same ceiling pattern as the detekt jvmTarget clamp
// in the consumer repos.
val buildLogicCompileVersion = buildLogicBytecodeVersion.toInt().coerceAtMost(26).toString()
val junitVersion = catalogVersion("junit-jupiter")

java {
    sourceCompatibility = JavaVersion.toVersion(buildLogicCompileVersion)
    targetCompatibility = JavaVersion.toVersion(buildLogicCompileVersion)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(buildLogicCompileVersion))
    }
}

dependencies {
    implementation("com.android.tools.build:gradle:$agpVersion")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$kotlinVersion")
    implementation("com.google.devtools.ksp:symbol-processing-gradle-plugin:$kspVersion")
    testImplementation(gradleTestKit())
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:$junitVersion")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The functional tests load Gradle plugins through Byte Buddy on Java 26.
    jvmArgs(
        "-Xshare:off",
        "--enable-native-access=ALL-UNNAMED",
        "-XX:+EnableDynamicAgentLoading",
    )
    if (Runtime.version().feature() >= 24) {
        jvmArgs("--sun-misc-unsafe-memory-access=allow")
    }
    testLogging {
        events(
            TestLogEvent.PASSED,
            TestLogEvent.SKIPPED,
            TestLogEvent.FAILED,
        )
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
        showStandardStreams = false
    }
}

publishing {
    repositories {
        val ciProjectId = providers.environmentVariable("CI_PROJECT_ID").orNull
        if (ciProjectId != null && ciProjectId.isNotEmpty()) {
            maven {
                name = "GitLab"
                url = uri("https://gitlab.com/api/v4/projects/$ciProjectId/packages/maven")
                // CI_JOB_TOKEN may write to the job's own project package registry.
                credentials(HttpHeaderCredentials::class) {
                    name = "Job-Token"
                    value = providers.environmentVariable("CI_JOB_TOKEN").get()
                }
                authentication {
                    create<HttpHeaderAuthentication>("header")
                }
            }
        }
    }
}
