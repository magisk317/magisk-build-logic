import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.publish.maven.MavenPublication

// Artifact-first kit publishing convention (Wave 1+). Shared kit repositories
// (magisk-xposed-kit first; the UI and KMP kits in later waves) apply this
// alongside their library plugin and get, in one place:
//
//   - a Maven publication per module: the AGP release component for Android
//     libraries, the java component for JVM libraries, and KGP's own
//     per-target publications for Kotlin Multiplatform modules;
//   - artifact naming inside one shared group: the root module takes
//     -Pmagisk.kit.rootArtifact, submodules take -Pmagisk.kit.artifactPrefix
//     plus the module name, so a whole kit family fits a group such as
//     io.github.magisk317.kit without name collisions between sibling kits;
//   - the version from -PpublishVersion / MAGISK_PUBLISH_VERSION with a
//     0.0.0-local fallback (same policy as magisk-build-logic itself);
//   - flavored modules (the distribution channel axis) opt in with a root
//     gradle.properties entry keyed by project name,
//     -Pmagisk.kit.flavoredPublish.<module>=<flavor>,<flavor>; each listed
//     flavor then publishes its "<flavor>Release" variant as
//     "<artifact>-<flavor>" instead of the bare release component (the ui-kit
//     governance module is the first consumer: its play/github flavors carry
//     genuinely different source sets and dependencies);
//   - the publishing project's own GitLab package registry as the publish
//     repository, written with the job's CI_JOB_TOKEN header credentials.
//
// The group is deliberately not set here: each kit root pins it for all of
// its projects, because the group identifies the family and the convention
// stays reusable across families.
plugins {
    `maven-publish`
}

version = providers.gradleProperty("publishVersion")
    .orElse(providers.environmentVariable("MAGISK_PUBLISH_VERSION"))
    .getOrElse("0.0.0-local")

val kitArtifactPrefix = providers.gradleProperty("magisk.kit.artifactPrefix").getOrElse("")
val kitRootArtifact = providers.gradleProperty("magisk.kit.rootArtifact").orNull

// Per-module flavor publishing opt-in (Wave 2). A module that compiles the
// distribution flavor axis has no bare "release" variant to publish; it names
// its flavors in a root gradle.properties entry keyed by its own project name
// (gradle.properties is read per build, not per module directory) and gets
// one publication per "<flavor>Release" variant, artifact id suffixed.
val flavoredPublish = providers.gradleProperty("magisk.kit.flavoredPublish.${project.name}")
    .orNull
    ?.split(',')
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }
    .orEmpty()

// AGP only creates a software component for a variant that is declared
// publishable, so declare it here - otherwise components["release"] does not
// exist at publication time. Flavored modules declare their <flavor>Release
// variants instead (they have no bare "release" variant). The api.dsl
// LibraryExtension is the type registered under AGP 9's new DSL
// (android.newDsl=true, the default); the same one magisk.android.library
// already configures. Sources jars are deliberately NOT published yet -
// wiring one for three module shapes (AGP, JVM, KMP) without a consumer that
// needs it is left to a later wave rather than guessed here.
pluginManager.withPlugin("com.android.library") {
    extensions.configure<LibraryExtension> {
        publishing {
            if (flavoredPublish.isEmpty()) {
                singleVariant("release")
            } else {
                flavoredPublish.forEach { singleVariant("${it}Release") }
            }
        }
    }
}

// The registry the artifacts land in is the project running the job, so the
// URL derives from CI_PROJECT_ID and no numeric project id is hardcoded.
publishing {
    repositories {
        val ciProjectId = providers.environmentVariable("CI_PROJECT_ID").orNull
        if (!ciProjectId.isNullOrEmpty()) {
            maven {
                name = "GitLab"
                url = uri("https://gitlab.com/api/v4/projects/$ciProjectId/packages/maven")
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

afterEvaluate {
    val isKitRoot = project == project.rootProject
    val baseName = if (isKitRoot) kitRootArtifact ?: project.name else kitArtifactPrefix + project.name

    // KGP registers the multiplatform publications itself once maven-publish
    // is applied; only the single-component shapes need a publication here.
    if (!pluginManager.hasPlugin("org.jetbrains.kotlin.multiplatform")) {
        publishing.publications {
            when {
                flavoredPublish.isNotEmpty() && pluginManager.hasPlugin("com.android.library") ->
                    flavoredPublish.forEach { flavor ->
                        register("mavenKit-$flavor", MavenPublication::class.java) {
                            artifactId = "$baseName-$flavor"
                            from(components["${flavor}Release"])
                        }
                    }
                pluginManager.hasPlugin("com.android.library") ->
                    register("mavenKit", MavenPublication::class.java) { from(components["release"]) }
                pluginManager.hasPlugin("java") ->
                    register("mavenKit", MavenPublication::class.java) { from(components["java"]) }
                else -> throw GradleException(
                    "magisk.maven.publish needs an Android library, a JVM library, or a " +
                        "Kotlin Multiplatform module; ${project.path} applies none of them.",
                )
            }
        }
    }

    // Rename the default project-name artifact ids to the kit family naming.
    // Where KGP has applied the "<name>-<target>" suffix of its per-target
    // publications by now, swapping the leading name preserves the suffix
    // (xposed-capture-jvm and so on); where the id is still the plain
    // project name, this pass renames it and the safety-net pass below
    // catches the target ids once KGP writes them. .all (not configureEach)
    // realizes what exists now and still covers later additions.
    publishing.publications.withType(MavenPublication::class.java).all {
        renameToKitFamily(baseName)
    }
}

// Second, idempotent rename pass at the very end of the configuration phase.
// KGP rewrites the "<name>-<target>" artifact ids of its per-target
// publications after the project-level afterEvaluate chain in some
// environments (deterministically on the arm64 eclipse-temurin CI image,
// deterministically absent on amd64 dev hosts), so a single afterEvaluate
// pass is not a guaranteed last writer there. projectsEvaluated fires after
// every project's afterEvaluate chain - as late as configuration-phase code
// may run - and renameToKitFamily skips ids already carrying the base name.
gradle.projectsEvaluated {
    val baseName =
        if (project == project.rootProject) kitRootArtifact ?: project.name
        else kitArtifactPrefix + project.name
    publishing.publications.withType(MavenPublication::class.java).all {
        renameToKitFamily(baseName)
    }
}

fun MavenPublication.renameToKitFamily(baseName: String) {
    if (artifactId == project.name) {
        artifactId = baseName
    } else if (artifactId.startsWith("${project.name}-") && !artifactId.startsWith(baseName)) {
        artifactId = baseName + artifactId.removePrefix(project.name)
    }
}
