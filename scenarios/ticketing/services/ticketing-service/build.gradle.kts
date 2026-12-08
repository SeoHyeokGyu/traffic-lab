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
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-validation")
}

// manifest 원본은 계약 모듈의 예시 하나다. 손으로 복사하지 않고 빌드할 때 클래스패스에 넣는다.
// 계약 모듈의 ExampleManifestTest 가 이 파일이 스키마에 맞는지 본다.
tasks.processResources {
    from(rootProject.file("platform/scenario-contract/src/main/openapi/examples/ticketing-manifest.json")) {
        into("scenario")
        rename { "manifest.json" }
    }
}
