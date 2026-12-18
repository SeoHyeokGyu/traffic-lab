package lab.traffic.sample;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.contract.api.ScenarioApi;
import lab.traffic.contract.model.Axis;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.PostprocessDefinition;
import lab.traffic.contract.model.ResponseClassDescriptions;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.Strategy;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.ValidationResult;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.contract.model.VerifyStatus;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 계약 확인용 스텁. 생성된 인터페이스를 구현해, 계약이 바뀌면 컴파일이 실패하는지 본다(결정 015). 모든 작업은 바로 끝난다. 실제 시나리오 서비스가 이 모양을 따라
 * 구현한다.
 */
@RestController
class SampleScenarioController implements ScenarioApi {

  private static final String STRATEGY_ID = "hello";

  @Override
  public ResponseEntity<Manifest> getManifest() {
    var strategy = new Strategy(STRATEGY_ID, "인사", "설정에서 받은 인사말을 돌려준다.", true, false);
    var axis = new Axis("greeting", "인사", List.of(strategy), STRATEGY_ID);
    var responseClasses =
        new ResponseClassDescriptions("200 응답", "없음", "없음", "5xx, 타임아웃, 연결 실패")
            .primaryRequest("GET /sample/hello");
    var manifest =
        new Manifest(
            "0.2",
            "sample",
            "2026-12-05.1",
            "샘플",
            "계약과 배포를 확인하는 시나리오",
            "확인용",
            "실제 실험용이 아니다.",
            List.of(axis),
            List.of(),
            List.of(LoadShape.RAMP_HOLD),
            List.of(),
            responseClasses,
            List.of(),
            new PostprocessDefinition(false));
    return ResponseEntity.ok(manifest);
  }

  @Override
  public ResponseEntity<ValidationResult> validateSettings(RunSettings runSettings) {
    return ResponseEntity.ok(new ValidationResult(true, List.of()));
  }

  @Override
  public ResponseEntity<TaskStatus> startPrepare(UUID runId, RunSettings runSettings) {
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getPrepare(UUID runId) {
    return ResponseEntity.ok(done(runId));
  }

  @Override
  public ResponseEntity<RunStatus> getRunStatus(UUID runId) {
    return ResponseEntity.ok(new RunStatus(runId, false));
  }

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
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<VerifyStatus> getVerify(UUID runId) {
    var result = new VerifyResult(true, List.of(), List.of(), false);
    return ResponseEntity.ok(new VerifyStatus(runId, TaskState.SUCCEEDED).result(result));
  }

  @Override
  public ResponseEntity<TaskStatus> startReset(UUID runId) {
    return accepted(done(runId));
  }

  @Override
  public ResponseEntity<TaskStatus> getReset(UUID runId) {
    return ResponseEntity.ok(done(runId));
  }

  /** manifest.faultTargets 가 비어 있어 ERROR_RATE 를 직접 만들지 않는다. */
  @Override
  public ResponseEntity<Void> applyScenarioFault(UUID runId, FaultCondition faultCondition) {
    return ResponseEntity.notFound().build();
  }

  @Override
  public ResponseEntity<Void> clearScenarioFaults(UUID runId) {
    return ResponseEntity.noContent().build();
  }

  private static TaskStatus done(UUID runId) {
    var now = OffsetDateTime.now();
    return new TaskStatus(runId, TaskState.SUCCEEDED).progress(1.0).startedAt(now).finishedAt(now);
  }

  private static ResponseEntity<TaskStatus> accepted(TaskStatus status) {
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
  }
}
