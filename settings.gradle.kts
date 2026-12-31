pluginManagement {
    repositories {
        maven {
            name = providers.gradleProperty("mavenCentralMirrorName").get()
            url = uri(providers.gradleProperty("mavenCentralMirrorUrl").get())
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("io.micronaut.build.shared.settings") version "8.4.0"
}

rootProject.name = "sourcegen-parent"

include("sourcegen-annotations")
include("sourcegen-model")
include("sourcegen-generator")
include("sourcegen-generator-java")
include("sourcegen-generator-kotlin")
include("sourcegen-generator-bytecode")
include("sourcegen-generator-bytecode-jdk")
include("sourcegen-bytecode-writer")
include("sourcegen-bytecode-writer-core")
include("sourcegen-bytecode-writer-jdk")
include("sourcegen-bytecode-writer-tck")
include("sourcegen-bom")

include("test-suite-java")
include("test-suite-bytecode")
include("test-suite-bytecode-jdk")
include("test-suite-differential")
// Needs micronaut-core 5.3 (micronaut-projects/micronaut-core#13179 compiles the generated sources in
// the Groovy compilation); the Groovy sources of the documentation snippets are kept here and verified against a core
// 5.3 snapshot until then.
//include("test-suite-groovy")
include("test-suite-kotlin")
include("test-suite-python")
include("test-suite-custom-annotations")
include("test-suite-custom-generators")
include("test-suite-custom-generators-kotlin")
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

configure<io.micronaut.build.MicronautBuildSettingsExtension> {
    importMicronautCatalog()
    importMicronautCatalog("micronaut-data")
    importMicronautCatalog("micronaut-validation")
}

dependencyResolutionManagement {
    repositories {
        maven {
            name = providers.gradleProperty("mavenCentralMirrorName").get()
            url = uri(providers.gradleProperty("mavenCentralMirrorUrl").get())
        }
        mavenCentral()
        maven {
            url = uri("https://www.jetbrains.com/intellij-repository/releases/")
            content {
                includeGroup("com.jetbrains.intellij.java")
            }
        }
    }
}
