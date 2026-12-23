import java.nio.file.Files
import java.nio.file.Path
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class MavenPublishPluginFunctionalTest {
    @TempDir
    lateinit var projectDir: Path

    private fun Path.write(content: String) {
        parent?.let(Files::createDirectories)
        Files.writeString(this, content)
    }

    @Test
    fun `publishes the kit root module under the root artifact name`() {
        projectDir.resolve("settings.gradle.kts").write(
            """
            rootProject.name = "magisk-xposed-kit"
            """.trimIndent(),
        )
        projectDir.resolve("gradle/libs.versions.toml").write(
            """
            [versions]
            javaBytecode = "21"
            """.trimIndent(),
        )
        projectDir.resolve("build.gradle.kts").write(
            """
            plugins {
                id("magisk.kotlin.library")
                id("magisk.maven.publish")
            }

            group = "io.github.magisk317.kit"

            publishing {
                repositories {
                    maven {
                        name = "TestLocal"
                        url = uri(layout.buildDirectory.dir("test-repo"))
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                "publishAllPublicationsToTestLocalRepository",
                "-Pmagisk.kit.rootArtifact=xposed-kit",
                "-PpublishVersion=9.9.9",
                "--stacktrace",
            )
            .build()

        val pom = projectDir.resolve("build/test-repo/io/github/magisk317/kit/xposed-kit/9.9.9/xposed-kit-9.9.9.pom")
        assertTrue(Files.isRegularFile(pom), "expected ${'$'}pom in output:\n${'$'}{result.output.take(800)}")
    }

    @Test
    fun `publishes an android library module from the release component`() {
        projectDir.resolve("settings.gradle.kts").write(
            """
            pluginManagement {
                repositories {
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = "kit-android-fixture"
            """.trimIndent(),
        )
        projectDir.resolve("gradle/libs.versions.toml").write(
            """
            [versions]
            compileSdk = "37"
            minSdk = "28"
            targetSdk = "37"
            javaBytecode = "27"
            buildTools = "38.0.0-rc2"
            """.trimIndent(),
        )
        projectDir.resolve("build.gradle.kts").write(
            """
            plugins {
                id("magisk.android.library")
                id("magisk.maven.publish")
            }

            group = "io.github.magisk317.kit"

            android {
                namespace = "io.github.magisk317.kitandroidfixture"
            }

            publishing {
                repositories {
                    maven {
                        name = "TestLocal"
                        url = uri(layout.buildDirectory.dir("test-repo"))
                    }
                }
            }
            """.trimIndent(),
        )

        // AGP 9 runs the new DSL by default; this test exists because the
        // convention once configured the removed legacy LibraryExtension and
        // no earlier fixture covered the Android path.
        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                "publishAllPublicationsToTestLocalRepository",
                "-Pmagisk.kit.rootArtifact=xposed-fixture",
                "-PpublishVersion=9.9.9",
                "--stacktrace",
            )
            .build()

        val pom = projectDir.resolve(
            "build/test-repo/io/github/magisk317/kit/xposed-fixture/9.9.9/xposed-fixture-9.9.9.pom",
        )
        assertTrue(Files.isRegularFile(pom), "expected ${'$'}pom in output:\n${'$'}{result.output.take(800)}")
        val pomText = Files.readString(pom)
        assertTrue(pomText.contains("<packaging>aar</packaging>"), pomText)
    }

    @Test
    fun `publishes one flavored publication per declared flavor`() {
        projectDir.resolve("settings.gradle.kts").write(
            """
            pluginManagement {
                repositories {
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = "kit-flavored-fixture"
            """.trimIndent(),
        )
        projectDir.resolve("gradle/libs.versions.toml").write(
            """
            [versions]
            compileSdk = "37"
            minSdk = "28"
            targetSdk = "37"
            javaBytecode = "27"
            buildTools = "38.0.0-rc2"
            """.trimIndent(),
        )
        projectDir.resolve("build.gradle.kts").write(
            """
            plugins {
                id("magisk.android.library")
                id("magisk.maven.publish")
            }

            group = "io.github.magisk317.kit"

            android {
                namespace = "io.github.magisk317.kitflavoredfixture"
                flavorDimensions += "distribution"
                productFlavors {
                    create("play") { dimension = "distribution" }
                    create("github") { dimension = "distribution" }
                }
            }

            publishing {
                repositories {
                    maven {
                        name = "TestLocal"
                        url = uri(layout.buildDirectory.dir("test-repo"))
                    }
                }
            }
            """.trimIndent(),
        )

        // The ui-kit governance shape: a flavored distribution-axis library
        // publishes one artifact per channel instead of a bare release.
        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                "publishAllPublicationsToTestLocalRepository",
                "-Pmagisk.kit.flavoredPublish.kit-flavored-fixture=play,github",
                "-Pmagisk.kit.rootArtifact=uikit-governance",
                "-PpublishVersion=9.9.9",
                "--stacktrace",
            )
            .build()

        for (flavor in listOf("play", "github")) {
            val pom = projectDir.resolve(
                "build/test-repo/io/github/magisk317/kit/uikit-governance-$flavor/9.9.9/uikit-governance-$flavor-9.9.9.pom",
            )
            assertTrue(Files.isRegularFile(pom), "expected pom for $flavor in output:\n${result.output.take(800)}")
            val pomText = Files.readString(pom)
            assertTrue(pomText.contains("<packaging>aar</packaging>"), pomText)
        }
    }

    @Test
    fun `renames submodule and multiplatform publications with the kit prefix`() {
        projectDir.resolve("settings.gradle.kts").write(
            """
            rootProject.name = "kit-fixture"
            include(":logging")
            include(":capture")
            """.trimIndent(),
        )
        projectDir.resolve("gradle/libs.versions.toml").write(
            """
            [versions]
            javaBytecode = "21"
            """.trimIndent(),
        )
        projectDir.resolve("build.gradle.kts").write(
            """
            tasks.register("printModel") {
                doLast {
                    subprojects.forEach { sub ->
                        val publishing = sub.extensions.findByName("publishing")
                            as org.gradle.api.publish.PublishingExtension?
                        publishing?.publications
                            ?.withType(org.gradle.api.publish.maven.MavenPublication::class.java)
                            ?.forEach { println("PUB ${'$'}{it.groupId}:${'$'}{it.artifactId}:${'$'}{it.version}") }
                    }
                }
            }
            """.trimIndent(),
        )
        projectDir.resolve("logging/build.gradle.kts").write(
            """
            plugins {
                id("magisk.kotlin.library")
                id("magisk.maven.publish")
            }

            group = "io.github.magisk317.kit"
            """.trimIndent(),
        )
        projectDir.resolve("capture/build.gradle.kts").write(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("magisk.maven.publish")
            }

            group = "io.github.magisk317.kit"

            kotlin {
                jvm()
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                "printModel",
                "-Pmagisk.kit.artifactPrefix=xposed-",
                "-PpublishVersion=9.9.9",
                "--stacktrace",
            )
            .build()

        assertTrue(
            result.output.contains("PUB io.github.magisk317.kit:xposed-logging:9.9.9"),
            result.output,
        )
        assertTrue(
            result.output.contains("PUB io.github.magisk317.kit:xposed-capture:9.9.9"),
            result.output,
        )
        assertTrue(
            result.output.contains("PUB io.github.magisk317.kit:xposed-capture-jvm:9.9.9"),
            result.output,
        )
    }
}
