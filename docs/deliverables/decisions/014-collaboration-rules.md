# 014. 협업 규칙

- 상태: 결정
- 관련: [마일스톤 M1](../../milestones.md#m1-설계--인프라-12주차)

## 결정

| 대상 | 방식 |
| --- | --- |
| 코드 (`platform/`, `scenarios/`, `frontend/`, `infra/`, 빌드 파일) | 기능 브랜치 → PR → CI 빌드 통과 → 스쿼시 머지. 리뷰 승인은 필수가 아니며 작성자를 포함해 누구나 머지할 수 있다 |
| 계약 · 스키마 (`platform/scenario-contract/`) | 코드와 같다. 계약이 바뀌는 PR은 그 계약을 쓰는 담당자에게 알리고, 머지 전에 볼 시간을 준다 |
| 문서 (`docs/`, `README.md`) | `main`에 바로 커밋한다 |

- 코드는 PR로만 들어간다. 문서만 바꾸는 커밋은 `main`에 직접 올린다.
- 커밋 메시지는 Conventional Commits(`feat:`, `fix:`, `docs:` 등)를 따른다.
- 브랜치 이름은 `<종류>/<짧은 설명>`으로 한다 (예: `feat/sample-service`).

## 이유

- 코드는 PR로 남겨 무엇이 바뀌었는지 서로 볼 수 있게 한다. 세 명이 따로 빠르게 진행하도록 리뷰 승인을 기다리지 않는다.
- 다른 사람의 시나리오를 깨는 변경은 CI 빌드와 계약 변경 알림으로 막는다.
- 문서는 결정과 정리가 잦고 서로 막지 않으므로 빠르게 반영한다.

## 남은 것

- GitHub Free 플랜의 비공개 저장소에서는 브랜치 보호와 규칙(ruleset)을 쓸 수 없다(API 확인: "Upgrade to GitHub Pro or make this repository public to enable this feature."). 규칙은 팀 약속으로 지키고, PR의 CI 결과를 머지 전에 확인한다.
