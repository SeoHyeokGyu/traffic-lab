plugins {
    id("traffic-lab.spring-service")
}

dependencies {
    implementation("org.springframework.cloud:spring-cloud-starter-gateway-server-webflux")
    implementation("org.springframework.cloud:spring-cloud-starter-netflix-eureka-client")
    implementation("org.springframework.cloud:spring-cloud-starter-loadbalancer")
    implementation("org.springframework.cloud:spring-cloud-starter-config")
}

// TicketingConnectTimeoutTest 가 읽는다. 설정만 바뀌어도 다시 테스트한다.
tasks.test {
    inputs.file(rootProject.file("infra/config-repo/gateway.yml"))
}
