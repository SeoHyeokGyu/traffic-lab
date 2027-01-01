import type {
  CreateRunsRequest,
  KillSwitch,
  RunBatch,
  RunListFilter,
  RunPage,
  RunSummary,
  ScenarioDetail,
  ScenarioSummary,
} from './contract';

export const MOCK_SCENARIO_DETAILS: Record<string, ScenarioDetail> = {
  ticketing: {
    available: true,
    manifestFetchedAt: '2026-12-06T05:30:00Z',
    manifest: {
      contractVersion: '0.2',
      scenarioId: 'ticketing',
      version: '2026-12-06.1',
      name: '좌석 지정 티켓 예매',
      summary: '공연 예매 오픈 순간 수천 명이 같은 좌석 배치도에서 경합하는 상황을 재현합니다.',
      problemType: '진입 제어 · 좌석 경합',
      description:
        '대기열 진입 → 순번 확인 → 입장 토큰 발급 → 좌석 점유 → 결제 흐름에서 진입 축과 좌석 점유 전략의 차이를 비교합니다.',
      axes: [
        {
          id: 'seat-hold',
          name: '좌석 점유',
          fixedStrategyId: 'pessimistic-lock',
          strategies: [
            {
              id: 'no-lock',
              name: '락 없음 (기준선)',
              description:
                '좌석 상태를 조회한 뒤 바로 점유로 갱신합니다. 중복 판매가 발생하는 기준선입니다.',
              baseline: true,
              verificationExpectedToFail: true,
              priority: 'P0',
            },
            {
              id: 'pessimistic-lock',
              name: 'DB 비관적 락',
              description: '`SELECT ... FOR UPDATE`로 좌석 행을 잠그고 점유합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'optimistic-lock',
              name: '낙관적 락',
              description: '버전 컬럼으로 충돌을 감지하고 일시적 충돌만 재시도합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'redis-distributed-lock',
              name: 'Redis 분산 락',
              description: '좌석별 분산 락과 펜싱 토큰으로 늦게 도착한 쓰기를 차단합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
          ],
        },
        {
          id: 'entry',
          name: '진입 제어',
          fixedStrategyId: 'no-queue',
          strategies: [
            {
              id: 'no-queue',
              name: '대기열 없음 (기준선)',
              description: '모든 요청이 좌석 점유 API로 바로 유입됩니다.',
              baseline: true,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'redis-queue',
              name: 'Redis 대기열',
              description: '초당 허용 인원만큼 입장 토큰을 발급해 백엔드 유입을 제어합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
          ],
        },
      ],
      settings: [
        {
          id: 'seatCount',
          name: '좌석 수',
          description: '가상 사용자 수보다 작게 설정해야 경합이 발생합니다.',
          type: 'INTEGER',
          unit: '석',
          defaultValue: 500,
          minimum: 50,
          maximum: 2000,
          constraintNote: '가상 사용자 수보다 작게 설정 권장',
        },
        {
          id: 'seatDistribution',
          name: '좌석 선택 분포',
          type: 'ENUM',
          defaultValue: 'front-heavy',
          options: [
            { value: 'front-heavy', label: '앞자리에 몰림 (상위 20% 열에 60%)' },
            { value: 'uniform', label: '고르게 분포' },
          ],
        },
        {
          id: 'holdSeconds',
          name: '점유 유지 시간',
          description: '실험 지속 시간보다 짧아야 점유 만료 후 재판매를 검증할 수 있습니다.',
          type: 'INTEGER',
          unit: '초',
          defaultValue: 20,
          minimum: 5,
          maximum: 120,
          constraintNote: '실험 지속 시간보다 짧아야 함',
        },
        {
          id: 'dbPoolSize',
          name: 'DB 커넥션 풀 크기',
          type: 'INTEGER',
          unit: '개',
          minimum: 1,
          maximum: 100,
        },
        {
          id: 'lockTimeoutSeconds',
          name: '락 대기 제한 시간',
          type: 'INTEGER',
          unit: '초',
          defaultValue: 3,
          minimum: 1,
          maximum: 10,
          appliesTo: ['pessimistic-lock', 'redis-distributed-lock'],
        },
        {
          id: 'maxRetries',
          name: '최대 재시도 횟수',
          type: 'INTEGER',
          unit: '회',
          defaultValue: 3,
          minimum: 1,
          maximum: 10,
          appliesTo: ['optimistic-lock'],
        },
        {
          id: 'admissionRatePerSecond',
          name: '초당 입장 허용 인원',
          type: 'INTEGER',
          unit: '명/초',
          defaultValue: 100,
          minimum: 10,
          maximum: 1000,
          appliesTo: ['redis-queue'],
        },
      ],
      loadShapes: ['RAMP_HOLD'],
      metrics: [
        {
          id: 'queueLength',
          name: '대기열 길이',
          unit: '명',
          source: 'SERVER',
          postprocessProgress: false,
        },
        {
          id: 'duplicateSales',
          name: '중복 판매 수',
          unit: '건',
          source: 'SERVER',
          postprocessProgress: false,
        },
        {
          id: 'lockWaitP95',
          name: '락 대기 시간 p95',
          unit: 'ms',
          source: 'SERVER',
          postprocessProgress: false,
        },
      ],
      responseClasses: {
        success: '좌석 점유 성공 (201)',
        rejected: '이미 점유·판매된 좌석, 매진, 입장 토큰 만료 (403/409/429)',
        contention: '낙관적 락 재시도 소진, 락 대기 시간 초과 (409)',
        failure: '5xx 서버 오류, 타임아웃, 연결 실패',
        primaryRequest: '좌석 점유 요청 (POST /ticketing/seats/{seatId}/hold)',
      },
      verificationChecks: [
        { id: 'noDoubleSale', description: '같은 좌석이 두 명 이상에게 확정된 건수 = 0' },
        { id: 'confirmedEqualsPaid', description: '확정된 좌석 수 = 결제 완료 수' },
        { id: 'noExpiredHolds', description: '점유 유지 시간이 지났는데 점유로 남은 좌석 = 0' },
      ],
      postprocess: { supported: false },
      faultTargets: [],
    },
  },
  subscription: {
    available: true,
    manifestFetchedAt: '2026-12-13T06:00:00Z',
    manifest: {
      contractVersion: '0.2',
      scenarioId: 'subscription',
      version: '2026-12-13.1',
      name: '공모주 청약',
      summary: '마감 직전 청약 신청이 몰리고, 마감 후 수량을 배정하고 환불액을 계산한다',
      problemType: '쓰기 폭주 · 일괄 처리',
      description:
        '청약 기간 내내 한산하다가 마감 직전에 쓰기 요청이 몰린다. 접수를 DB에 바로 저장할지 Kafka에 쌓아두고 컨슈머가 저장할지 비교하고, 마감 후 배정 배치와 환불액 계산을 수행한다.',
      axes: [
        {
          id: 'intake',
          name: '접수 저장',
          fixedStrategyId: 'direct-db',
          strategies: [
            {
              id: 'direct-db',
              name: 'DB 직접 저장',
              description:
                '청약 요청을 받을 때마다 PostgreSQL에 바로 저장한다. 마감 직전 쓰기 폭주 시 DB 병목이 나타나는 기준선.',
              baseline: true,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'kafka',
              name: 'Kafka 비동기 저장',
              description:
                'Kafka 발행(acks 확인) 후 응답하고, 컨슈머가 청약 ID 기준으로 중복 없이 배치 저장한다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'in-memory-batch',
              name: '메모리 버퍼 배치 저장',
              description:
                '브로커 없이 앱 메모리 큐에 모았다가 배치 INSERT한다. 브로커 오버헤드와 프로세스 장애 시 유실 위험을 비교한다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P1',
            },
            {
              id: 'redis-stream',
              name: 'Redis Streams 버퍼 저장',
              description:
                'Redis Streams에 적재 후 응답하고 컨슈머가 배치 저장한다. Kafka 대비 지연과 메모리 사용량을 비교한다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P1',
            },
          ],
        },
        {
          id: 'allocation',
          name: '배정 배치',
          fixedStrategyId: 'single-batch',
          strategies: [
            {
              id: 'single-batch',
              name: '단일 배치',
              description: '마감 후 단일 배치로 균등 배정·runId 시드 추첨·환불액 계산을 수행한다.',
              baseline: true,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'partitioned-batch',
              name: '분할 병렬 배치',
              description:
                '청약자를 여러 파티션으로 나누어 병렬로 균등 배정 및 환불액 계산을 수행한다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P1',
            },
          ],
        },
      ],
      settings: [
        {
          id: 'totalShares',
          name: '공모 수량',
          type: 'INTEGER',
          unit: '주',
          minimum: 1,
          defaultValue: 10000,
        },
        {
          id: 'maxSharesPerUser',
          name: '1인 청약 한도',
          type: 'INTEGER',
          unit: '주',
          minimum: 1,
          defaultValue: 100,
        },
        {
          id: 'sharePrice',
          name: '공모가',
          type: 'INTEGER',
          unit: '원',
          minimum: 1,
          defaultValue: 10000,
          description: '증거금 및 환불액 계산 기준 단가 (증거금률 100%)',
        },
        {
          id: 'normalRps',
          name: '평소 초당 요청 수',
          type: 'INTEGER',
          unit: 'req/s',
          minimum: 1,
          defaultValue: 50,
        },
        {
          id: 'peakRps',
          name: '최고 초당 요청 수',
          type: 'INTEGER',
          unit: 'req/s',
          minimum: 1,
          defaultValue: 500,
          constraintNote: '평소 초당 요청 수보다 크거나 같게',
        },
        {
          id: 'surgeStartBeforeDeadlineSeconds',
          name: '몰림 시작 시점',
          type: 'INTEGER',
          unit: '초 전',
          minimum: 1,
          defaultValue: 20,
          constraintNote: '마감 시각보다 짧게',
        },
        {
          id: 'deadlineSeconds',
          name: '마감 시각',
          type: 'INTEGER',
          unit: '초',
          minimum: 5,
          defaultValue: 60,
          description: '부하 시작 후 청약이 마감되는 시점',
        },
        {
          id: 'afterDeadlineSeconds',
          name: '마감 후 요청 시간',
          type: 'INTEGER',
          unit: '초',
          minimum: 0,
          defaultValue: 10,
          description: '마감 시각 이후에도 요청을 보내 거절 여부를 확인하는 시간',
        },
        {
          id: 'kafkaConsumerCount',
          name: '컨슈머 수',
          type: 'INTEGER',
          unit: '개',
          minimum: 1,
          defaultValue: 3,
          appliesTo: ['kafka'],
        },
        {
          id: 'kafkaBatchSize',
          name: '한 번에 저장하는 건수',
          type: 'INTEGER',
          unit: '건',
          minimum: 1,
          defaultValue: 100,
          appliesTo: ['kafka'],
        },
        {
          id: 'inMemoryBatchSize',
          name: '메모리 배치 크기',
          type: 'INTEGER',
          unit: '건',
          minimum: 1,
          defaultValue: 100,
          appliesTo: ['in-memory-batch'],
        },
        {
          id: 'inMemoryFlushIntervalMillis',
          name: '메모리 플러시 주기',
          type: 'INTEGER',
          unit: 'ms',
          minimum: 10,
          defaultValue: 100,
          appliesTo: ['in-memory-batch'],
        },
        {
          id: 'redisStreamBatchSize',
          name: 'Redis Streams 배치 크기',
          type: 'INTEGER',
          unit: '건',
          minimum: 1,
          defaultValue: 100,
          appliesTo: ['redis-stream'],
        },
        {
          id: 'allocationPartitions',
          name: '분할 수',
          type: 'INTEGER',
          unit: '개',
          minimum: 1,
          defaultValue: 4,
          appliesTo: ['partitioned-batch'],
        },
        {
          id: 'postprocessTimeoutSeconds',
          name: '후처리 제한 시간',
          type: 'INTEGER',
          unit: '초',
          minimum: 1,
          defaultValue: 120,
          description: '넘으면 실험은 FAILED가 된다',
        },
      ],
      loadShapes: ['DEADLINE_SURGE'],
      metrics: [
        {
          id: 'peakIntakeTps',
          name: '최고 접수 TPS',
          unit: '건/초',
          source: 'LOAD',
          description: '마감 직전 구간의 초당 접수 성공 수',
          postprocessProgress: false,
        },
        {
          id: 'intakeLatencyP99',
          name: '접수 지연 p99',
          unit: 'ms',
          source: 'LOAD',
          description: '청약 신청 요청의 응답 시간',
          postprocessProgress: false,
        },
        {
          id: 'confirmationLatencyP95',
          name: '접수 확정까지 걸린 시간 p95',
          unit: 'ms',
          source: 'SERVER',
          description: '요청 수신부터 DB 저장 완료까지. 전략 간 공정한 비교에 쓰는 주 지표',
          prometheusName: 'subscription_confirmation_seconds',
          postprocessProgress: false,
        },
        {
          id: 'pendingCount',
          name: '저장 대기 건수',
          unit: '건',
          source: 'SERVER',
          description: '버퍼에 쌓였지만 아직 DB에 저장되지 않은 접수 수',
          prometheusName: 'subscription_pending_count',
          appliesTo: ['kafka', 'in-memory-batch', 'redis-stream'],
          postprocessProgress: false,
        },
        {
          id: 'afterDeadlineRejected',
          name: '마감 후 거절 건수',
          unit: '건',
          source: 'SERVER',
          description: '마감 시각 이후에 들어와 거절된 신청 수',
          prometheusName: 'subscription_after_deadline_rejected_total',
          postprocessProgress: false,
        },
        {
          id: 'allocationProgress',
          name: '배정 진행률',
          unit: 'ratio',
          source: 'SERVER',
          description: '배정이 끝난 청약자 ÷ 전체 청약자',
          prometheusName: 'subscription_allocation_progress',
          postprocessProgress: true,
        },
        {
          id: 'allocationDuration',
          name: '배정 배치 처리 시간',
          unit: 'ms',
          source: 'SERVER',
          description: '배정 시작부터 환불액 계산 완료까지 걸린 시간',
          prometheusName: 'subscription_allocation_duration_millis',
          postprocessProgress: false,
        },
        {
          id: 'allocationThroughput',
          name: '초당 배정 처리 건수',
          unit: '건/초',
          source: 'SERVER',
          description: '후처리 구간의 배정 처리 속도',
          prometheusName: 'subscription_allocation_processed_total',
          postprocessProgress: false,
        },
      ],
      events: [],
      responseClasses: {
        primaryRequest: '청약 신청 요청',
        success: '청약 접수 성공',
        rejected: '마감 후 신청, 청약 한도 초과, 같은 사람의 중복 신청',
        contention: '없음',
        failure: '5xx, 타임아웃, 연결 실패',
      },
      verificationChecks: [
        {
          id: 'noLostSubscriptions',
          description: '접수 성공 응답 수 = DB에 저장된 청약 수 (유실 = 0)',
        },
        {
          id: 'noDuplicateSubscriptions',
          description:
            '같은 청약 ID가 두 번 저장된 건수 = 0, 같은 사람의 청약이 둘 이상인 건수 = 0',
        },
        {
          id: 'noAfterDeadlineAccepted',
          description: '마감 시각 이후 서버가 수신한 신청이 접수된 건수 = 0',
        },
        {
          id: 'allocationSumMatches',
          description: '배정 수량의 합 = min(공모 수량, 청약 수량의 합)',
        },
        {
          id: 'allocatedNotExceedRequested',
          description: '사람마다 배정 수량 ≤ 청약 수량',
        },
        {
          id: 'refundAndAllocatedEqualsDeposit',
          description: '사람마다 환불액 + 배정 금액 = 예치한 증거금',
        },
        {
          id: 'noUnallocatedSubscriptions',
          description: '배정을 받지 못했거나 환불액이 계산되지 않은 청약 = 0',
        },
      ],
      postprocess: {
        supported: true,
        timeoutSettingId: 'postprocessTimeoutSeconds',
      },
      faultTargets: [],
    },
  },
  delivery: {
    available: false,
    manifestFetchedAt: '2026-12-06T05:30:00Z',
    manifest: {
      contractVersion: '0.2',
      scenarioId: 'delivery',
      version: '2026-12-06.1',
      name: '점심 피크 배달 주문',
      summary: '외부 결제 API 지연·장애가 무관한 가게 조회 API까지 번지는 전파 범위를 측정합니다.',
      problemType: '외부 API 장애 전파',
      description:
        'Toxiproxy 지연/실패 주입 환경에서 타임아웃, 즉시 재시도, 지수 백오프, 서킷브레이커 전략의 장애 격리와 회복 시간을 비교합니다.',
      axes: [
        {
          id: 'resilience',
          name: '장애 격리 전략',
          fixedStrategyId: 'timeout-only',
          strategies: [
            {
              id: 'timeout-only',
              name: '타임아웃만 (기준선)',
              description: '재시도나 서킷브레이커 없이 기본 타임아웃으로만 호출합니다.',
              baseline: true,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'immediate-retry',
              name: '즉시 재시도',
              description: '실패 시 대기 없이 즉시 재시도합니다. 재시도 증폭 현상을 확인합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'backoff-retry',
              name: '대기 시간 증가 재시도',
              description: '지수 백오프로 재시도 간격을 늘려 외부 API 부하를 완화합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
            {
              id: 'circuit-breaker',
              name: '서킷브레이커',
              description:
                '실패율 임계치 초과 시 회로를 열어 즉시 실패를 반환하고 스레드를 보호합니다.',
              baseline: false,
              verificationExpectedToFail: false,
              priority: 'P0',
            },
          ],
        },
      ],
      settings: [
        {
          id: 'storeReadRatio',
          name: '가게 조회 요청 비율',
          type: 'INTEGER',
          unit: '%',
          defaultValue: 50,
          minimum: 10,
          maximum: 90,
        },
        {
          id: 'paymentTimeoutMillis',
          name: '결제 호출 타임아웃',
          type: 'INTEGER',
          unit: 'ms',
          defaultValue: 2000,
          minimum: 200,
          maximum: 10000,
        },
        {
          id: 'circuitFailureRateThreshold',
          name: '서킷브레이커 실패율 임계치',
          type: 'INTEGER',
          unit: '%',
          defaultValue: 50,
          minimum: 10,
          maximum: 90,
          appliesTo: ['circuit-breaker'],
        },
      ],
      loadShapes: ['RAMP_HOLD'],
      metrics: [
        {
          id: 'retryAmplification',
          name: '재시도 증폭 배수',
          unit: 'x',
          source: 'SERVER',
          postprocessProgress: false,
        },
        {
          id: 'storeReadP99',
          name: '가게 조회 지연 p99',
          unit: 'ms',
          source: 'LOAD',
          postprocessProgress: false,
        },
      ],
      responseClasses: {
        success: '주문 완료',
        rejected: '서킷 열림으로 즉시 거절',
        contention: '없음',
        failure: '5xx, 타임아웃, 주입된 결제 API 실패',
        primaryRequest: '주문 생성 요청',
      },
      verificationChecks: [
        { id: 'noDuplicatePayment', description: '같은 주문에 결제 승인 2건 이상 = 0' },
        { id: 'noOrphanPayment', description: '실패 주문에 남은 결제 승인 = 0' },
      ],
      postprocess: { supported: false },
      faultTargets: [
        {
          id: 'payment-api',
          name: '모의 결제 API',
          description: '외부 결제 API 호출 경로(Toxiproxy `payment-api` 프록시)',
          kinds: ['LATENCY', 'ERROR_RATE', 'DISCONNECT'],
        },
      ],
    },
  },
};

export const MOCK_SCENARIOS: ScenarioSummary[] = Object.values(MOCK_SCENARIO_DETAILS).map(
  ({ manifest, available }) => ({
    scenarioId: manifest.scenarioId,
    name: manifest.name,
    summary: manifest.summary,
    problemType: manifest.problemType,
    strategyCount: manifest.axes.reduce((sum, axis) => sum + axis.strategies.length, 0),
    available,
  }),
);

const initialRuns: RunSummary[] = [
  {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000004',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000004',
    batchIndex: 0,
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId: 'pessimistic-lock' },
    state: 'RUNNING',
    requestedBy: 'yang',
    createdAt: '2026-12-06T06:20:00Z',
    startedAt: '2026-12-06T06:20:12Z',
    summary: {
      avgTps: 412.4,
      avgSuccessTps: 389.1,
      latencyMillis: { p50: 28, p95: 84, p99: 142 },
      errorRate: 0.002,
      rejectionRate: 0.054,
      contentionRate: 0.001,
    },
  },
  {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000003',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000003',
    batchIndex: 0,
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId: 'optimistic-lock' },
    state: 'QUEUED',
    queuePosition: 1,
    requestedBy: 'yang',
    createdAt: '2026-12-06T06:21:05Z',
  },
  {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000002',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000002',
    batchIndex: 0,
    scenarioId: 'ticketing',
    strategy: { axisId: 'seat-hold', strategyId: 'no-lock' },
    state: 'COMPLETED',
    requestedBy: 'seo',
    createdAt: '2026-12-06T05:50:00Z',
    startedAt: '2026-12-06T05:50:09Z',
    finishedAt: '2026-12-06T05:51:22Z',
    summary: {
      avgTps: 520.8,
      maxTps: 610.0,
      avgSuccessTps: 518.2,
      latencyMillis: { p50: 14, p95: 36, p99: 61 },
      errorRate: 0.0,
      rejectionRate: 0.005,
      contentionRate: 0.0,
    },
  },
  {
    runId: '9f4c2a10-7b1e-4d3a-9c81-100000000001',
    batchId: '9f4c2a10-7b1e-4d3a-9c81-000000000001',
    batchIndex: 0,
    scenarioId: 'subscription',
    strategy: { axisId: 'intake', strategyId: 'kafka' },
    state: 'COMPLETED',
    requestedBy: 'kim',
    createdAt: '2026-12-06T04:40:00Z',
    startedAt: '2026-12-06T04:40:15Z',
    finishedAt: '2026-12-06T04:41:55Z',
    summary: {
      avgTps: 785.0,
      maxTps: 1180.0,
      avgSuccessTps: 781.4,
      latencyMillis: { p50: 9, p95: 24, p99: 48 },
      errorRate: 0.001,
      rejectionRate: 0.004,
      contentionRate: 0.0,
    },
  },
];

export interface SafetyHistoryEvent {
  id: string;
  kind: 'KILL_SWITCH_ENGAGED' | 'KILL_SWITCH_RELEASED' | 'AUTO_ABORT';
  actor: string;
  at: string;
  detail: string;
  abortedCount?: number;
}

export interface RecordingMeta {
  recorded: boolean;
  isPublic: boolean;
  featured: boolean;
  recordedAt?: string;
}

let mockRunsStore: RunSummary[] = [...initialRuns];
let mockKillSwitch: KillSwitch = { engaged: false };

let mockSafetyHistory: SafetyHistoryEvent[] = [
  {
    id: 'safety-evt-1',
    kind: 'AUTO_ABORT',
    actor: 'system',
    at: '2026-12-05T14:22:10Z',
    detail: '자동 중단: 호스트 메모리 91.4% (3초 연속 임계 초과)',
    abortedCount: 1,
  },
];

let mockRecordings: Record<string, RecordingMeta> = {
  '9f4c2a10-7b1e-4d3a-9c81-100000000002': {
    recorded: true,
    isPublic: true,
    featured: true,
    recordedAt: '2026-12-06T05:55:00Z',
  },
  '9f4c2a10-7b1e-4d3a-9c81-100000000001': {
    recorded: true,
    isPublic: false,
    featured: true,
    recordedAt: '2026-12-06T04:50:00Z',
  },
};

function notifyKillSwitchChanged(next: KillSwitch): void {
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent<KillSwitch>('traffic-lab:kill-switch', { detail: next }));
  }
}

export function getMockScenarios(): ScenarioSummary[] {
  return MOCK_SCENARIOS;
}

export function getMockScenarioDetail(scenarioId: string): ScenarioDetail | null {
  return MOCK_SCENARIO_DETAILS[scenarioId] ?? null;
}

export function getMockRuns(): RunSummary[] {
  return mockRunsStore;
}

const MOCK_PAGE_SIZE = 20;

/** 서버의 GET /api/runs 와 같은 규칙으로 거르고 자른다. */
export function getMockRunPage(page: number, filter: RunListFilter = {}): RunPage {
  const from = filter.from ? Date.parse(filter.from) : Number.NEGATIVE_INFINITY;
  const to = filter.to ? Date.parse(filter.to) : Number.POSITIVE_INFINITY;
  const matching = mockRunsStore
    .filter((run) => {
      const createdAt = Date.parse(run.createdAt);
      return (
        (!filter.scenario || run.scenarioId === filter.scenario) &&
        (!filter.strategy || run.strategy.strategyId === filter.strategy) &&
        (!filter.status || run.state === filter.status) &&
        createdAt >= from &&
        createdAt < to
      );
    })
    .sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt));
  const start = page * MOCK_PAGE_SIZE;
  return {
    items: matching.slice(start, start + MOCK_PAGE_SIZE),
    page,
    size: MOCK_PAGE_SIZE,
    total: matching.length,
  };
}

export function getMockRunById(runId: string): RunSummary | null {
  return mockRunsStore.find((run) => run.runId === runId) ?? null;
}

export function getMockKillSwitch(): KillSwitch {
  return mockKillSwitch;
}

export function engageMockKillSwitch(actor = 'admin'): KillSwitch {
  const now = new Date().toISOString();
  let abortedCount = 0;

  mockRunsStore = mockRunsStore.map((run) => {
    if (
      run.state === 'QUEUED' ||
      run.state === 'PREPARING' ||
      run.state === 'RUNNING' ||
      run.state === 'VERIFYING'
    ) {
      abortedCount += 1;
      return {
        ...run,
        state: 'ABORTED',
        queuePosition: undefined,
        finishedAt: now,
      };
    }
    return run;
  });

  mockKillSwitch = { engaged: true, engagedAt: now, engagedBy: actor };
  mockSafetyHistory = [
    {
      id: crypto.randomUUID(),
      kind: 'KILL_SWITCH_ENGAGED',
      actor,
      at: now,
      detail:
        abortedCount > 0
          ? `킬 스위치 활성화: 진행·대기 중 실험 ${abortedCount}건 즉시 중단`
          : '킬 스위치 활성화: 새 실험 요청 차단',
      abortedCount,
    },
    ...mockSafetyHistory,
  ];
  notifyKillSwitchChanged(mockKillSwitch);
  return mockKillSwitch;
}

export function releaseMockKillSwitch(actor = 'admin'): KillSwitch {
  const now = new Date().toISOString();
  mockKillSwitch = { engaged: false };
  mockSafetyHistory = [
    {
      id: crypto.randomUUID(),
      kind: 'KILL_SWITCH_RELEASED',
      actor,
      at: now,
      detail: '킬 스위치 해제: 새 실험 요청 허용',
    },
    ...mockSafetyHistory,
  ];
  notifyKillSwitchChanged(mockKillSwitch);
  return mockKillSwitch;
}

export function getMockSafetyHistory(): SafetyHistoryEvent[] {
  return mockSafetyHistory;
}

export function getMockRecordingMap(): Record<string, RecordingMeta> {
  return { ...mockRecordings };
}

export function updateMockRecording(
  runId: string,
  patch: Partial<RecordingMeta>,
): Record<string, RecordingMeta> {
  const targetRun = mockRunsStore.find((r) => r.runId === runId);
  if (targetRun?.state !== 'COMPLETED') {
    throw new Error('완료(COMPLETED) 상태의 실험만 녹화로 지정할 수 있습니다.');
  }

  const current: RecordingMeta = mockRecordings[runId] ?? {
    recorded: false,
    isPublic: false,
    featured: false,
  };

  const nextRecorded = patch.recorded ?? current.recorded;
  const nextMeta: RecordingMeta = nextRecorded
    ? {
        recorded: true,
        isPublic: patch.isPublic ?? current.isPublic,
        featured: patch.featured ?? current.featured,
        recordedAt: current.recordedAt ?? new Date().toISOString(),
      }
    : {
        recorded: false,
        isPublic: false,
        featured: false,
      };

  const nextMap: Record<string, RecordingMeta> = { ...mockRecordings, [runId]: nextMeta };

  // 시나리오당 대표 녹화는 하나만 유지
  if (nextMeta.featured) {
    for (const run of mockRunsStore) {
      if (run.runId !== runId && run.scenarioId === targetRun.scenarioId && nextMap[run.runId]) {
        nextMap[run.runId] = { ...nextMap[run.runId], featured: false };
      }
    }
  }

  mockRecordings = nextMap;
  return { ...mockRecordings };
}

export function deleteMockRun(runId: string): void {
  if (mockRecordings[runId]?.recorded) {
    throw new Error('녹화로 지정된 실험은 녹화 지정을 해제한 뒤에만 삭제할 수 있습니다.');
  }
  mockRunsStore = mockRunsStore.filter((run) => run.runId !== runId);
}

export function createMockRuns(request: CreateRunsRequest): RunBatch {
  if (mockKillSwitch.engaged) {
    throw new Error('킬 스위치가 활성화되어 새 실험을 등록할 수 없습니다.');
  }
  const batchId = crypto.randomUUID();
  const queuedCount = mockRunsStore.filter((r) => r.state === 'QUEUED').length;
  const now = new Date().toISOString();

  const created: RunSummary[] = Array.from({ length: request.repeat }, (_, index) => ({
    runId: crypto.randomUUID(),
    batchId,
    batchIndex: index,
    scenarioId: request.scenarioId,
    strategy: request.run.strategy,
    state: 'QUEUED',
    queuePosition: queuedCount + index + 1,
    requestedBy: 'local-runner',
    createdAt: now,
  }));

  mockRunsStore = [...created.reverse(), ...mockRunsStore];
  return { batchId, runs: created };
}
