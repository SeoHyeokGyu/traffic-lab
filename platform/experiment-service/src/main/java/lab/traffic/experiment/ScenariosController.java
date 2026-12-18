package lab.traffic.experiment;

import java.util.List;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.ScenarioSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 프런트엔드에 시나리오 목록과 상세(manifest)를 제공하는 API. */
@RestController
@RequestMapping("/api/scenarios")
@RequiredArgsConstructor
class ScenariosController {

  private final ScenarioRegistryService scenarioRegistry;

  @GetMapping
  List<ScenarioSummary> listScenarios() {
    return scenarioRegistry.listScenarios();
  }

  @GetMapping("/{scenarioId}")
  ResponseEntity<ScenarioDetail> getScenario(@PathVariable String scenarioId) {
    return scenarioRegistry
        .getScenario(scenarioId)
        .map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.notFound().build());
  }
}
