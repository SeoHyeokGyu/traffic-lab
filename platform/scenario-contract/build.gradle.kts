// 시나리오 계약과 실험 API (결정 015). 원본은 src/main/openapi 의 YAML 이고,
// Java 인터페이스와 DTO 는 빌드할 때 만든다. 생성된 코드는 커밋하지 않는다.
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    `java-library`
    alias(libs.plugins.openapi.generator)
}

group = "lab.traffic"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.versions.java.get().toInt())
    }
}

repositories {
    mavenCentral()
}

dependencies {
    api(platform("org.springframework.boot:spring-boot-dependencies:${libs.versions.spring.boot.get()}"))
    api("org.springframework:spring-web")
    api("org.springframework:spring-context")
    api("jakarta.validation:jakarta.validation-api")
    api("jakarta.annotation:jakarta.annotation-api")
    api("tools.jackson.core:jackson-databind")

    testImplementation("org.springframework.boot:spring-boot-starter-validation")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // 예시 파일이 바뀌면 테스트를 다시 돌린다.
    inputs.dir("src/main/openapi/examples").withPathSensitivity(PathSensitivity.RELATIVE)
}

val generateContract by tasks.registering(GenerateTask::class) {
    generatorName = "spring"
    inputSpec = layout.projectDirectory.file("src/main/openapi/contract.yaml")
    outputDir = layout.buildDirectory.dir("generated/openapi")
    // 태그마다 인터페이스 하나: ScenarioApi(대상 서비스), ScenariosApi · RunsApi · SafetyApi(experiment-service)
    apiPackage = "lab.traffic.contract.api"
    modelPackage = "lab.traffic.contract.model"
    globalProperties = mapOf("apis" to "", "models" to "")
    // 지표 값은 BigDecimal 이 필요 없다.
    typeMappings = mapOf("number" to "Double")
    configOptions = mapOf(
        "interfaceOnly" to "true",
        "useSpringBoot4" to "true",
        "useJackson3" to "true",
        "useTags" to "true",
        "skipDefaultInterface" to "true",
        "documentationProvider" to "none",
        "annotationLibrary" to "none",
        "openApiNullable" to "false",
        "useBeanValidation" to "true",
        "sourceFolder" to "src/main/java",
    )
}

val validateContract by tasks.registering(org.openapitools.generator.gradle.plugin.tasks.ValidateTask::class) {
    inputSpec = layout.projectDirectory.file("src/main/openapi/contract.yaml")
    recommend = true
}

sourceSets.main {
    java.srcDir(generateContract.flatMap { it.outputDir.dir("src/main/java") })
}

tasks.compileJava {
    dependsOn(generateContract)
}

tasks.check {
    dependsOn(validateContract)
}
