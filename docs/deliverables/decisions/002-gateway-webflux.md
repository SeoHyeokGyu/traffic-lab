# 002. Gateway 구현 방식 (§9 #7)

- 상태: 결정
- 관련: [기능 상세 명세 §9](../../features.md#9-결정-필요-사항) #7, [M1 인프라 설계](../../design/m1-spring-cloud-infra.md) §5.3

## 결정

Spring Cloud Gateway의 WebFlux 판을 쓴다.
스타터는 `spring-cloud-starter-gateway-server-webflux`이고, 설정은 `spring.cloud.gateway.server.webflux.*` 아래에 둔다.

## 고려한 선택지

| 선택지 | 장점 | 단점 |
| --- | --- | --- |
| WebFlux 판 (채택) | Redis 토큰 버킷 rate limit(`RequestRateLimiter`)이 들어 있어 토큰 버킷 전략(§5.1, P1)을 따로 만들지 않아도 된다 | 필터를 직접 짜면 리액티브 코드로 써야 한다 |
| WebMVC 판 | 서블릿 방식이라 다른 서비스와 코드 형태가 같다 | rate limit을 Bucket4j로 따로 붙여야 한다 |

## 이유

1차 범위에서 Gateway가 맡는 일은 입장 토큰 검증 정도라, 리액티브로 짜야 하는 코드가 적다.
P1의 토큰 버킷 전략을 만들 때 드는 작업을 줄이는 쪽을 골랐다.

## 영향

- Gateway에 들어가는 필터는 블로킹 호출을 하지 않는다. Redis는 리액티브 클라이언트로 쓴다.
- 대상 서비스는 이 결정과 상관없이 서블릿 방식(가상 스레드)으로 만든다.
