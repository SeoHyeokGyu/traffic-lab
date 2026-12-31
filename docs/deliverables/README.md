# 산출물

> 상태: 초안 (팀 검토 후 확정)
> 프로젝트를 진행하면서 남기는 문서를 이 폴더에 모은다. 무엇을 만들지 정하는 계획 문서(기능 상세 명세, 시나리오 후보, 로드맵, 마일스톤)는 한 단계 위 `docs/`에 둔다.

## 목록

경로는 이 폴더 기준이다. 상태는 미작성 / 작성 중 / 확정으로 적는다.

| 상태 | 산출물 | 마일스톤 | 위치 | 내용 |
| --- | --- | --- | --- | --- |
| 확정 | 시나리오 계약 · 플랫폼 API 명세 | M1 | `platform/scenario-contract/src/main/openapi/contract.yaml`, 설계는 [`design/scenario-contract.md`](../design/scenario-contract.md) | 계약 엔드포인트와 실험 실행 API의 요청 · 응답 |
| 확정 | 지표 · SSE 메시지 스키마 | M1 | 계약과 같은 OpenAPI 파일의 `components/schemas` ([결정 기록 015](decisions/015-contract-first.md)) | 화면과 지표 파이프라인이 주고받는 형식 |
| 작성 중 | 결정 기록 | M1 ~ | `decisions/` (결정당 파일 하나) | 결정한 내용, 고려한 선택지, 이유 |
| 작성 중 | 데이터 모델 | M1 ~ M2 | `data-model.md` | 시나리오별 테이블과 정합성 검증식이 쓰는 컬럼 |
| 확정 | 장애 조건 설정 형식 (계약 변경안) | M1 | `fault-condition-contract.md` | `FaultCondition`, `manifest.faultTargets` 등 계약 변경의 근거와 규칙 (담당 C, A 검토 완료) |
| 작성 중 | 비교 화면(S-07) 결과 요약 형식 | M1 | `comparison-summary-format.md` | 비교 화면 구성, 요약 지표 표, 기준 대비 변화 계산, 조건 경고 규칙 (담당 C, 팀 검토 전) |
| 작성 중 | 기능 명세 §5.3 빈칸 점검 | M1 | `features-5.3-gaps.md` | 명세에 빠진 항목과 제안. 팀 점검 후 `features.md`에 반영 |
| 확정 | 화면 와이어프레임 | M1 | `wireframes/README.md` | 실험 설정(S-03), 실행 모니터(S-04), 결과 상세(S-05) ASCII 와이어프레임 |
| 확정 | 실험 결과 보고서 양식 | M1 | `results/TEMPLATE.md` | 조건, 전략별 수치, 그래프, 결론, 한계. 보고할 것을 먼저 정해 측정 지표가 빠지지 않게 한다 |
| 작성 중 | 실행 가이드 | M2 | `setup.md` | 로컬 실행, Compose profile, 배포 방법 |
| 작성 중 | 기준 측정 결과 | M2 | `baseline.md` | 서버 용량, 서비스별 메모리, 가상 사용자 상한 |
| 미작성 | 시나리오별 실험 결과 보고서 | M5 | `results/<시나리오>.md` | 양식에 따라 작성 |
| 미작성 | 운영 안내 | M6 | `operations.md` | 녹화 지정, 킬 스위치, 장애 조건이 남았을 때의 정리 방법 |
| 미작성 | 회고 | M7 | `retrospective.md` | 계획과 실제의 차이, 줄인 범위와 이유 |

- API 명세와 메시지 스키마는 코드와 따로 놀지 않도록 이 폴더가 아니라 코드 저장소 안에 둔다. 만들면 위 표의 위치 칸에 경로를 적는다.
- 와이어프레임을 이미지로 남기면 `wireframes/`에 둔다.

## 폴더 구조 (예정)

```
docs/deliverables/
├── README.md          # 이 문서
├── decisions/         # 결정 기록. 파일 이름은 번호-제목 (예: 017-load-generator-virtual-threads.md)
├── results/           # 실험 결과 보고서. TEMPLATE.md + 시나리오별 파일
├── wireframes/        # 화면 와이어프레임 이미지
├── data-model.md
├── setup.md
├── baseline.md
├── operations.md
└── retrospective.md
```
