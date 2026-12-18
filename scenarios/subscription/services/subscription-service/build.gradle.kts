plugins {
    id("traffic-lab.spring-service")
}

dependencies {
    implementation(project(":platform:scenario-contract"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    // 일반 CRUD·도메인 모델은 JPA, 대량 배치 INSERT·배정·정합성 검증은 JdbcClient 병행(결정 016).
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.cloud:spring-cloud-starter-netflix-eureka-client")
    implementation("org.springframework.cloud:spring-cloud-starter-loadbalancer")
    implementation("org.springframework.cloud:spring-cloud-starter-config")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-validation")
}

// manifest 원본은 계약 모듈의 예시 하나다. 손으로 복사하지 않고 빌드할 때 클래스패스에 넣는다.
// 계약 모듈의 ExampleManifestTest 가 이 파일이 스키마에 맞는지 본다.
tasks.processResources {
    from(rootProject.file("platform/scenario-contract/src/main/openapi/examples/subscription-manifest.json")) {
        into("scenario")
        rename { "manifest.json" }
    }
}
