plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
    gradlePluginPortal()
}

// openapiGeneratorVersion is defined in buildSrc/gradle.properties
// but can be overridden via system property: -DopenapiGeneratorVersion=7.11.0
val openapiGeneratorVersion: String = System.getProperty("openapiGeneratorVersion")
    ?: project.findProperty("openapiGeneratorVersion") as String

dependencies {
    implementation("org.openapitools:openapi-generator-gradle-plugin:$openapiGeneratorVersion")
    implementation("org.openapitools:openapi-generator:$openapiGeneratorVersion")
    implementation(localGroovy())
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.2")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
    providers.gradleProperty("javaTemplateDir").orNull?.let { systemProperty("javaTemplateDir", it) }
}
