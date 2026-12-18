package lab.traffic.subscription.internal;

import java.util.UUID;
import lab.traffic.contract.api.ScenarioApi;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.ValidationResult;
import lab.traffic.contract.model.VerifyStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** 5.2 공모주 청약 시나리오 계약 어댑터. 요청을 내부 컴포넌트에 위임한다. */
@RestController
@RequiredArgsConstructor
class SubscriptionScenarioController implements ScenarioApi {

  private final ScenarioManifest scenarioManifest;
  private final SettingsValidator settingsValidator;
  private final RunLifecycleManager lifecycleManager;

  @Override
  public ResponseEntity<Manifest> getManifest() {
    return scenarioManifest
        .find()
        .map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).build());
  }

  @Override
  public ResponseEntity<ValidationResult> validateSettings(RunSettings runSettings) {
    return ResponseEntity.ok(settingsValidator.validate(runSettings));
  }

  @Override
  public ResponseEntity<TaskStatus> startPrepare(UUID runId, RunSettings runSettings) {
    return accepted(lifecycleManager.startPrepare(runId, runSettings));
  }

  @Override
  public ResponseEntity<TaskStatus> getPrepare(UUID runId) {
    return ResponseEntity.ok(lifecycleManager.getPrepare(runId));
  }

  @Override
  public ResponseEntity<RunStatus> getRunStatus(UUID runId) {
    return ResponseEntity.ok(lifecycleManager.getRunStatus(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> startPostprocess(UUID runId) {
    return accepted(lifecycleManager.startPostprocess(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getPostprocess(UUID runId) {
    return ResponseEntity.ok(lifecycleManager.getPostprocess(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> startVerify(UUID runId) {
    return accepted(lifecycleManager.startVerify(runId));
  }

  @Override
  public ResponseEntity<VerifyStatus> getVerify(UUID runId) {
    return ResponseEntity.ok(lifecycleManager.getVerify(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> startReset(UUID runId) {
    return accepted(lifecycleManager.startReset(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getReset(UUID runId) {
    return ResponseEntity.ok(lifecycleManager.getReset(runId));
  }

  /** 5.2 의 manifest.faultTargets 는 비어 있어 애플리케이션 내 장애를 직접 주입하지 않는다. */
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
