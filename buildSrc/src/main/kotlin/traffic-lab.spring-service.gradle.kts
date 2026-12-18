import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    id("org.springframework.boot")
}

val libs = the<VersionCatalogsExtension>().named("libs")

group = "lab.traffic"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.findVersion("java").get().requiredVersion.toInt())
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation(platform(libs.findLibrary("spring-cloud-bom").get()))
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")

    compileOnly(platform(SpringBootPlugin.BOM_COORDINATES))
    compileOnly("org.projectlombok:lombok")
    annotationProcessor(platform(SpringBootPlugin.BOM_COORDINATES))
    annotationProcessor("org.projectlombok:lombok")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testCompileOnly(platform(SpringBootPlugin.BOM_COORDINATES))
    testCompileOnly("org.projectlombok:lombok")
    testAnnotationProcessor(platform(SpringBootPlugin.BOM_COORDINATES))
    testAnnotationProcessor("org.projectlombok:lombok")
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// Dockerfile 이 모듈과 무관하게 같은 파일명을 복사하도록 고정한다.
tasks.bootJar {
    archiveFileName = "app.jar"
}

tasks.jar {
    enabled = false
}
