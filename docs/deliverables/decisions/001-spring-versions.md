# 001. Spring Boot · Spring Cloud 버전

- 상태: 결정
- 관련: [마일스톤 M1](../../milestones.md#m1-설계--인프라-12주차) 공통, [M1 인프라 설계](../../design/m1-spring-cloud-infra.md) §3

## 결정

Java 25, Spring Boot 4.2.x, Spring Cloud 2026.0.x를 쓴다. 패치 버전은 `gradle/libs.versions.toml`에서만 정한다.

## 고려한 선택지

| 선택지 | 장점 | 단점 |
| --- | --- | --- |
| Boot 4.2.x + Cloud 2026.0.x (채택) | Config, Gateway, Eureka의 보안 수정이 들어 있다. 프로젝트 기간 내내 지원되는 최신 트레인이다 | 2026-11-20에 GA가 된 직후라 서드파티 라이브러리 호환 문제를 먼저 만날 수 있다 |
| Boot 4.1.x + Cloud 2025.1.x | 팀이 써 본 Boot 버전이다. 2025.1.2부터 Boot 4.1을 공식 지원한다 | 2026.0.0에 들어간 보안 수정이 이 줄에도 나왔는지 발표에 없다 |

## 이유

이 프로젝트가 직접 쓰는 Gateway, Eureka, Config에 보안 수정이 있었고, 새로 시작하는 저장소라 올릴 기존 코드가 없다.
Boot 4.1에서 4.2로 바뀌는 부분은 스캐폴드 단계에서 만나므로 비용이 작다.

## 다시 볼 조건

스캐폴드에서 필요한 라이브러리가 Boot 4.2를 지원하지 않으면 Boot 4.1.x + Cloud 2025.1.x로 내리고 이 기록을 고친다.

## 근거

- [Spring Cloud 2026.0.0 발표](https://spring.io/blog/2026/11/20/spring-cloud-2026-0-0-has-been-released/)
- [Spring Cloud 릴리스 트레인 호환 표](https://spring.io/projects/spring-cloud)
