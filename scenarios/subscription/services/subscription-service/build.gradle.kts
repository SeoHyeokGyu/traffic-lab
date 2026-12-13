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
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-validation")
}

// TODO: platform/scenario-contract/src/main/openapi/examples/subscription-manifest.json 추가 시
// ticketing-service 처럼 processResources 에서 scenario/manifest.json 으로 복사한다.
