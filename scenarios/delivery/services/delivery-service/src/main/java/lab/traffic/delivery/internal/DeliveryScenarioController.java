package lab.traffic.delivery.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lab.traffic.contract.api.ScenarioApi;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.FaultKind;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.ValidationResult;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.contract.model.VerifyStatus;
import lab.traffic.delivery.payment.ExternalMockClient;
import lab.traffic.delivery.repository.OrderRepository;
import lab.traffic.delivery.repository.StoreRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestController;

/**
 * 5.3 시나리오 계약. 한 번에 실험 하나만 받는다(계약 문서 §2): 준비된 runId가 있으면 다른 runId의 prepare는 409다. 장애 주입 모듈이
 * ERROR_RATE 를 걸면 {@code external-mock}에 그대로 넘긴다(장애 조건 형식 §3).
 */
@RestController
class DeliveryScenarioController implements ScenarioApi {

  private final Manifest manifest = ScenarioManifest.load();
  private final RunState runState;
  private final StoreRepository storeRepository;
  private final OrderRepository orderRepository;
  private final ExternalMockClient externalMockClient;
  private final DeliveryVerifier verifier;
  private final Map<UUID, VerifyResult> verifyResults = new ConcurrentHashMap<>();

  DeliveryScenarioController(
      RunState runState,
      StoreRepository storeRepository,
      OrderRepository orderRepository,
      ExternalMockClient externalMockClient,
      DeliveryVerifier verifier) {
    this.runState = runState;
    this.storeRepository = storeRepository;
    this.orderRepository = orderRepository;
    this.externalMockClient = externalMockClient;
    this.verifier = verifier;
  }

  @Override
  public ResponseEntity<Manifest> getManifest() {
    return ResponseEntity.ok(manifest);
  }

  // TODO: 항목끼리의 조건(orderAmountMinWon ≤ orderAmountMaxWon 등)을 검사한다.
  @Override
  public ResponseEntity<ValidationResult> validateSettings(RunSettings runSettings) {
    return ResponseEntity.ok(new ValidationResult(true, List.of()));
  }

  /**
   * 이전 실험의 잔여 데이터를 지우고 가게를 만든다(§4.7, 데이터 모델 §4.4). 같은 runId로 다시 보낸 것(계약 문서 §2 "다시 보내도 안전하다")이면 지금
   * 상태를 그대로 돌려주고 데이터는 건드리지 않는다 — 매번 지우고 다시 만들면 재전송 때마다 이미 쌓인 결과가 사라진다.
   */
  @Override
  public ResponseEntity<TaskStatus> startPrepare(UUID runId, RunSettings runSettings) {
    var settings = RunState.Settings.fromRunSettings(runSettings.getSettings());
    switch (runState.start(runId, settings)) {
      case OTHER_RUN_CONFLICT -> throw conflict(runId);
      case SAME_RUN_RETRY -> {
        // 데이터는 이미 이 runId 로 준비돼 있다. 다시 지우고 만들지 않는다.
      }
      case FRESH_START -> {
        storeRepository.deleteByRunId(runId);
        orderRepository.deleteByRunId(runId);
        externalMockClient.resetRun(runId);
        externalMockClient.clearFault();
        storeRepository.createStores(runId, settings.storeCount());
      }
    }
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getPrepare(UUID runId) {
    runState.require(runId);
    return ResponseEntity.ok(done(runId));
  }

  /** 5.3 은 매진 같은 시나리오 종료 조건이 없다. */
  @Override
  public ResponseEntity<RunStatus> getRunStatus(UUID runId) {
    runState.require(runId);
    return ResponseEntity.ok(new RunStatus(runId, false));
  }

  /** 5.3 은 후처리가 없다(manifest postprocess.supported = false). */
  @Override
  public ResponseEntity<TaskStatus> startPostprocess(UUID runId) {
    return ResponseEntity.notFound().build();
  }

  @Override
  public ResponseEntity<TaskStatus> getPostprocess(UUID runId) {
    return ResponseEntity.notFound().build();
  }

  @Override
  public ResponseEntity<TaskStatus> startVerify(UUID runId) {
    runState.require(runId);
    verifyResults.put(runId, verifier.verify(runId));
    return accepted(done(runId));
  }

  /**
   * {@code runState.require}를 안 쓴다 — {@code startReset}이 {@code verifyResults}와 {@code runState}를
   * 같이 지우므로, reset 뒤에 플랫폼이 늦게 폴링해도 깨끗한 404를 받아야 한다(500 이 아니라).
   */
  @Override
  public ResponseEntity<VerifyStatus> getVerify(UUID runId) {
    var result = verifyResults.get(runId);
    if (result == null) {
      throw problem(HttpStatus.NOT_FOUND, "verify 를 먼저 시작한다: " + runId);
    }
    return ResponseEntity.ok(new VerifyStatus(runId, TaskState.SUCCEEDED).result(result));
  }

  /** 실험이 남긴 주문 · 가게 행과 external-mock 기록을 지운다. 이미 지워졌으면 바로 SUCCEEDED 다. */
  @Override
  public ResponseEntity<TaskStatus> startReset(UUID runId) {
    orderRepository.deleteByRunId(runId);
    storeRepository.deleteByRunId(runId);
    externalMockClient.resetRun(runId);
    verifyResults.remove(runId);
    runState.clear(runId);
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getReset(UUID runId) {
    return ResponseEntity.ok(done(runId));
  }

  /**
   * ERROR_RATE 만 받는다. 5.3 은 결제 API 실패율을 {@code external-mock}이 직접 돌려준다(장애 조건 형식 §3). LATENCY ·
   * DISCONNECT 는 장애 주입 모듈이 Toxiproxy 로 직접 거는 것이라 여기로 오면 안 된다.
   */
  @Override
  public ResponseEntity<Void> applyScenarioFault(UUID runId, FaultCondition faultCondition) {
    runState.require(runId);
    if (faultCondition.getKind() != FaultKind.ERROR_RATE) {
      throw problem(
          HttpStatus.BAD_REQUEST, "5.3 은 ERROR_RATE 만 직접 받는다: " + faultCondition.getKind());
    }
    var errorRatePercent = faultCondition.getErrorRatePercent();
    if (errorRatePercent == null) {
      throw problem(HttpStatus.BAD_REQUEST, "errorRatePercent 가 없다");
    }
    externalMockClient.applyFault(runId, errorRatePercent);
    return ResponseEntity.noContent().build();
  }

  @Override
  public ResponseEntity<Void> clearScenarioFaults(UUID runId) {
    runState.require(runId);
    externalMockClient.clearFault();
    return ResponseEntity.noContent().build();
  }

  private static ErrorResponseException conflict(UUID runId) {
    return problem(HttpStatus.CONFLICT, "다른 실험이 준비 중이거나 실행 중이다. 요청한 runId: " + runId);
  }

  private static ErrorResponseException problem(HttpStatus status, String detail) {
    return new ErrorResponseException(
        status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }

  private static TaskStatus done(UUID runId) {
    var now = OffsetDateTime.now();
    return new TaskStatus(runId, TaskState.SUCCEEDED).progress(1.0).startedAt(now).finishedAt(now);
  }

  private static ResponseEntity<TaskStatus> accepted(TaskStatus status) {
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
  }
}
