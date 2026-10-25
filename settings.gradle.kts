pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories {
    maven { url = uri("third_party/maven"); content { includeGroup("ai.moonshine") } }
    google(); mavenCentral()
} }
rootProject.name = "PetalAssistant"
include(":app")
