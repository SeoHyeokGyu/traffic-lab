package lab.traffic.ticketing.internal;

import java.util.List;
import java.util.UUID;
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
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** 5.1 시나리오 계약(계약 문서 §2). 형식만 맞추고 하는 일은 {@link RunLifecycle} 에 있다. */
@RestController
@RequiredArgsConstructor
class TicketingScenarioController implements ScenarioApi {

  private static final String NOT_IMPLEMENTED = "not implemented";

  private final Manifest manifest;
  private final RunLifecycle lifecycle;

  @Override
  public ResponseEntity<Manifest> getManifest() {
    return ResponseEntity.ok(manifest);
  }

  @Override
  public ResponseEntity<ValidationResult> validateSettings(RunSettings runSettings) {
    var errors = lifecycle.validate(runSettings);
    return ResponseEntity.ok(new ValidationResult(errors.isEmpty(), errors));
  }

  @Override
  public ResponseEntity<TaskStatus> startPrepare(UUID runId, RunSettings runSettings) {
    return accepted(lifecycle.startPrepare(runId, runSettings));
  }

  @Override
  public ResponseEntity<TaskStatus> getPrepare(UUID runId) {
    return ResponseEntity.ok(lifecycle.prepareStatus(runId));
  }

  // TODO: 매진이면 endConditionMet 를 참으로 돌려준다.
  @Override
  public ResponseEntity<RunStatus> getRunStatus(UUID runId) {
    lifecycle.requireCurrent(runId);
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
    lifecycle.requirePrepared(runId);
    return accepted(new TaskStatus(runId, TaskState.SUCCEEDED));
  }

  // TODO: data-model.md §2.5 의 검증식을 실제로 계산한다. 그 전까지는 모든 검증식을 통과하지 못한 것으로 돌려준다.
  @Override
  public ResponseEntity<VerifyStatus> getVerify(UUID runId) {
    lifecycle.requirePrepared(runId);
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

  @Override
  public ResponseEntity<TaskStatus> startReset(UUID runId) {
    return accepted(lifecycle.startReset(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getReset(UUID runId) {
    return ResponseEntity.ok(lifecycle.resetStatus(runId));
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

  private static ResponseEntity<TaskStatus> accepted(TaskStatus status) {
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
  }
}
