plugins {
    id("traffic-lab.spring-service")
}

dependencies {
    implementation(project(":platform:load-runner-api"))
    implementation(project(":platform:scenario-contract"))
    implementation("org.springframework.boot:spring-boot-starter-web")

    // 시나리오별 가상 사용자 부하 모듈은 빌드 시 runtimeOnly 로 묶고 ServiceLoader 로 찾는다(결정 018).
    runtimeOnly(project(":scenarios:sample:load"))
    runtimeOnly(project(":scenarios:subscription:load"))
    runtimeOnly(project(":scenarios:ticketing:load"))
}
