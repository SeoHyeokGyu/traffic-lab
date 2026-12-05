# 015. 계약 작성 방식

- 상태: 결정
- 관련: [기능 상세 명세 §7.1](../../features.md#71-코드-구조와-배포-단위) 시나리오 계약, [마일스톤 M1](../../milestones.md#m1-설계--인프라-12주차) A

## 결정

시나리오 계약과 실험 실행 API 모두 계약을 먼저 쓴다(spec-first). 지표 · SSE 메시지 스키마도 같은 OpenAPI 파일의 `components/schemas`에 둔다.

- 원본: `platform/scenario-contract/`의 OpenAPI YAML. 사람이 직접 쓴다.
- 생성: OpenAPI 생성기로 Java 인터페이스 · DTO를 빌드 때 만든다(커밋하지 않는다). TypeScript 타입은 `frontend/src/api/contract.gen.ts`에 커밋하고, CI가 커밋된 파일이 계약과 맞는지 검사한다.
- 구현이 계약과 다르면 컴파일이 실패하게 한다.
- 계약 변경은 PR로 하고, 그 계약을 구현하거나 쓰는 담당자에게 알려 머지 전에 볼 시간을 준다(결정 014).

## 고려한 선택지

| 선택지 | 장점 | 단점 |
| --- | --- | --- |
| 계약 먼저 (채택) | 코드 없이 검토 · 승인할 수 있어 세 시나리오와 화면이 동시에 시작한다 | YAML을 손으로 쓰고, 생성기를 빌드에 붙인다 |
| 코드 먼저 (springdoc) | 익숙하고 문서가 코드와 어긋나지 않는다 | 구현 전에는 검토할 계약이 없다. 시나리오 계약은 B · C가 구현하므로 A 코드에서 뽑을 수 없다 |

SSE 스키마를 JSON Schema 별도 파일로 두는 안은 생성 도구가 둘로 늘어 뺐다. TypeScript 타입을 원본으로 두는 안은 Java 쪽이 손으로 맞춰야 해 뺐다.

## 남은 것

- 생성기: Java는 OpenAPI Generator(`spring`, 인터페이스만, Spring Boot 4 · Jackson 3), TypeScript는 `openapi-typescript`로 정했다. 원본은 `contract.yaml` 한 파일이다. 둘로 나누면 파일을 넘는 참조가 중복 모델로 생성된다([시나리오 계약 설계](../../design/scenario-contract.md) §1).
- SSE는 OpenAPI가 스트림을 직접 표현하지 못하므로, 메시지 하나의 스키마만 정의하고 이벤트 이름과 순서는 계약 문서에 글로 적는다.
