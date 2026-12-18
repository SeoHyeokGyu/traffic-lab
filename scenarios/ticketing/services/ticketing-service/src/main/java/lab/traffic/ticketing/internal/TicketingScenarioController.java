package lab.traffic.ticketing.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import lab.traffic.contract.api.ScenarioApi;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.ValidationResult;
import lab.traffic.contract.model.VerificationCheckResult;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.contract.model.VerifyStatus;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestController;

/**
 * 5.1 시나리오 계약의 뼈대. manifest 만 실제 값이고, 나머지 작업은 바로 SUCCEEDED 로 끝나는 스텁이다. 한 번에 실험 하나만 받는다(계약 문서 §2):
 * 준비된 runId 가 있으면 다른 runId 의 prepare 는 409 다.
 */
@RestController
class TicketingScenarioController implements ScenarioApi {

  private static final String NOT_IMPLEMENTED = "not implemented";

  private final Manifest manifest = ScenarioManifest.load();
  private final AtomicReference<UUID> currentRun = new AtomicReference<>();

  @Override
  public ResponseEntity<Manifest> getManifest() {
    return ResponseEntity.ok(manifest);
  }

  // TODO: 항목끼리의 조건(좌석 수 < 가상 사용자 수, 점유 유지 시간 < 지속 시간)을 검사한다.
  @Override
  public ResponseEntity<ValidationResult> validateSettings(RunSettings runSettings) {
    return ResponseEntity.ok(new ValidationResult(true, List.of()));
  }

  // TODO: 이전 실험 데이터를 지우고, 전략을 고르고, 좌석을 만든다(§4.7). 지금은 runId 만 기억한다.
  @Override
  public ResponseEntity<TaskStatus> startPrepare(UUID runId, RunSettings runSettings) {
    if (!currentRun.compareAndSet(null, runId) && !runId.equals(currentRun.get())) {
      throw conflict(runId);
    }
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getPrepare(UUID runId) {
    requireCurrent(runId);
    return ResponseEntity.ok(done(runId));
  }

  // TODO: 매진이면 endConditionMet 를 참으로 돌려준다.
  @Override
  public ResponseEntity<RunStatus> getRunStatus(UUID runId) {
    requireCurrent(runId);
    return ResponseEntity.ok(new RunStatus(runId, false));
  }

  /** 5.1 은 후처리가 없다(manifest postprocess.supported = false). */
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
    requireCurrent(runId);
    return accepted(done(runId));
  }

  // TODO: data-model.md §2.5 의 검증식을 실제로 계산한다. 그 전까지는 모든 검증식을 통과하지 못한 것으로 돌려준다.
  @Override
  public ResponseEntity<VerifyStatus> getVerify(UUID runId) {
    requireCurrent(runId);
    var checks =
        manifest.getVerificationChecks().stream()
            .map(
                check ->
                    new VerificationCheckResult(check.getId(), false, 0).actual(NOT_IMPLEMENTED))
            .toList();
    var result = new VerifyResult(false, checks, List.of(), false);
    return ResponseEntity.ok(
        new VerifyStatus(runId, TaskState.SUCCEEDED).message(NOT_IMPLEMENTED).result(result));
  }

  // TODO: 실험이 남긴 좌석 · 점유 · 결제 행과 Redis 키를 지운다. 이미 지워졌으면 바로 SUCCEEDED 다.
  @Override
  public ResponseEntity<TaskStatus> startReset(UUID runId) {
    currentRun.compareAndSet(runId, null);
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getReset(UUID runId) {
    return ResponseEntity.ok(done(runId));
  }

  /** 5.1 의 manifest.faultTargets 는 비어 있어 ERROR_RATE 를 직접 만들지 않는다. */
  @Override
  public ResponseEntity<Void> applyScenarioFault(UUID runId, FaultCondition faultCondition) {
    return ResponseEntity.notFound().build();
  }

  @Override
  public ResponseEntity<Void> clearScenarioFaults(UUID runId) {
    return ResponseEntity.noContent().build();
  }

  private void requireCurrent(UUID runId) {
    if (!runId.equals(currentRun.get())) {
      throw problem(HttpStatus.NOT_FOUND, "준비된 실험이 아니다: " + runId);
    }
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
