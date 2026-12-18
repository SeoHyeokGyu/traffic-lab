package lab.traffic.experiment;

import lab.traffic.contract.model.KillSwitch;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 킬 스위치 제어 API. */
@RestController
@RequestMapping("/api/kill-switch")
@RequiredArgsConstructor
class SafetyController {

  private final ExperimentOrchestrator orchestrator;

  @GetMapping
  KillSwitch getKillSwitch() {
    return orchestrator.getKillSwitch();
  }

  @PostMapping
  ResponseEntity<KillSwitch> engageKillSwitch() {
    return ResponseEntity.accepted().body(orchestrator.engageKillSwitch());
  }

  @DeleteMapping
  KillSwitch releaseKillSwitch() {
    return orchestrator.releaseKillSwitch();
  }
}
