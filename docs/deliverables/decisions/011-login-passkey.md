# 011. 로그인 방식 (§9 #1)

- 상태: 결정
- 관련: [기능 상세 명세 §4.11](../../features.md#411-인증과-권한-f-auth-01-f-auth-02), [§9](../../features.md#9-결정-필요-사항) #1, [결정 기록 012](012-edge-domain-nginx.md)

## 결정

Spring Security의 패스키(WebAuthn)로 로그인한다. 비밀번호와 외부 로그인 서비스는 쓰지 않는다.

- 의존성: `spring-security-webauthn` (버전은 Boot BOM이 관리한다).
- 패스키 첫 등록은 Spring Security의 일회용 토큰 로그인(One-Time Token)으로 한다.
  관리자가 허용 목록에 있는 계정의 등록 링크를 만들어 직접 전달하고, 받은 사람은 그 링크로 한 번 로그인해 패스키를 등록한다.
- 첫 관리자는 서버 비밀값(환경 변수)으로 정한 일회용 토큰으로 등록한다.
- 패스키와 사용자 정보는 플랫폼 DB에 JDBC 저장소(`JdbcPublicKeyCredentialUserEntityRepository`, `JdbcUserCredentialRepository`)로 저장한다.
  기본값인 메모리 저장소를 쓰면 재시작할 때 등록한 패스키가 사라진다.
- 계정 하나에 패스키를 여러 개 등록할 수 있다. 기기를 잃어버리면 관리자가 등록 링크를 다시 만들고, 그 계정의 기존 패스키를 지운다.
- 패스키는 도메인(rpId)에 묶인다. 운영은 결정 012의 서브도메인, 로컬 개발은 `localhost`를 쓴다.

## 고려한 선택지

| 선택지 | 장점 | 단점 |
| --- | --- | --- |
| Spring Security 패스키 (채택) | 외부 서비스와 비밀번호가 없다. Boot 4에 들어 있어 컨테이너가 늘지 않는다 | 첫 등록, 기기 분실, 패스키 저장을 직접 만든다 |
| GitHub OAuth | 작업이 가장 적다. 팀원 모두 GitHub 계정이 있다 | 외부(GitHub)에 기댄다. OAuth 앱과 콜백 설정이 필요하다 |
| 외부 IdP (Authentik, Keycloak 등) | 패스키와 OIDC를 다 준다 | 수백 MB ~ 1GB 이상을 써 서버 한 대에서 측정 자원과 경쟁한다 |

## 남은 것

- 세션은 `experiment-service` 한 대의 메모리에 둔다. Spring Session JDBC를 쓰면 WebAuthn 객체 직렬화 문제가 보고돼 있어, 세션을 DB에 두려면 먼저 확인한다.
- 등록 링크 유효 시간, 계정당 패스키 수 상한은 구현할 때 정한다.

## 근거

- [Spring Security Passkeys](https://docs.spring.io/spring-security/reference/servlet/authentication/passkeys.html)
- [Passkey와 Spring Session 직렬화 문제 (Broadcom KB)](https://knowledge.broadcom.com/external/article/432996/using-passkey-with-spring-security-autho.html)
