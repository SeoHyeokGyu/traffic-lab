plugins {
    id("traffic-lab.spring-service")
}

dependencies {
    implementation(project(":platform:scenario-contract"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    // JPA 대신 JdbcClient 를 쓴다. 락 전략은 SQL 자체가 실험 대상이다(결정 016).
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.cloud:spring-cloud-starter-netflix-eureka-client")
    implementation("org.springframework.cloud:spring-cloud-starter-loadbalancer")
    implementation("org.springframework.cloud:spring-cloud-starter-config")
    // 생성된 ScenarioApi 의 @Valid 는 구현이 있어야 동작한다. 없으면 필수 값이 빠진 설정이 조용히 통과한다.
    implementation("org.springframework.boot:spring-boot-starter-validation")
    runtimeOnly("org.postgresql:postgresql")

    // 락과 풀은 실제 PostgreSQL 로만 확인할 수 있다. 로컬에 Docker 가 없으면 건너뛰고, CI 에서는 꼭 돈다(DockerCheck).
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
}

// manifest 원본은 계약 모듈의 예시 하나다. 손으로 복사하지 않고 빌드할 때 클래스패스에 넣는다.
// 계약 모듈의 ExampleManifestTest 가 이 파일이 스키마에 맞는지 본다.
tasks.processResources {
    from(rootProject.file("platform/scenario-contract/src/main/openapi/examples/ticketing-manifest.json")) {
        into("scenario")
        rename { "manifest.json" }
    }
}

// 경합 테스트를 20번씩 되풀이해 오래 걸린다. 클래스마다 컨테이너와 포트가 따로라 나눠 돌려도 서로 닿지 않는다.
tasks.test {
    maxParallelForks = 2
}
