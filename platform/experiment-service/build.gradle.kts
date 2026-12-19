plugins {
    id("traffic-lab.spring-service")
}

dependencies {
    implementation(project(":platform:scenario-contract"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    // load-runner 콜백 본문을 계약 모델의 제약(@NotNull 등)으로 검사한다.
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // 실험 · 상태 전이 저장(platform-db). 단순 저장이라 JdbcClient 로 SQL 을 그대로 쓴다(결정 016).
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.cloud:spring-cloud-starter-netflix-eureka-client")
    implementation("org.springframework.cloud:spring-cloud-starter-loadbalancer")
    implementation("org.springframework.cloud:spring-cloud-starter-config")
    runtimeOnly("org.postgresql:postgresql")

    // PostgreSQL 이 필요한 테스트(JdbcRunStoreTest, ExperimentServiceApplicationTest)는 로컬에 Docker 가 없으면 건너뛰고, CI 에서는 꼭 돈다(DockerCheck).
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testRuntimeOnly("org.postgresql:postgresql")
}
