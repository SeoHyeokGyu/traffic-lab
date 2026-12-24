plugins {
    `java-library`
}

group = "lab.traffic.ticketing"

base {
    archivesName = "ticketing-load"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.versions.java.get().toInt())
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":platform:load-runner-api"))

    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:${libs.versions.spring.boot.get()}"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    // 기본값이 manifest 와 같은지 본다.
    testImplementation("tools.jackson.core:jackson-databind")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    val manifest = rootProject.file("platform/scenario-contract/src/main/openapi/examples/ticketing-manifest.json")
    inputs.file(manifest).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("ticketing.manifest", manifest.path)
}
