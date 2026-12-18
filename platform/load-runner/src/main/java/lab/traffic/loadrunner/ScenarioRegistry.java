package lab.traffic.loadrunner;

import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.function.Function;
import java.util.stream.Collectors;
import lab.traffic.loadrunner.api.LoadScenario;
import org.springframework.stereotype.Component;

/** ServiceLoader 로 클래스패스의 LoadScenario 구현체들을 찾아 시나리오 ID 로 색인한다(결정 018). */
@Component
class ScenarioRegistry {

  private final Map<String, LoadScenario> scenarios;

  ScenarioRegistry() {
    this.scenarios =
        ServiceLoader.load(LoadScenario.class).stream()
            .map(ServiceLoader.Provider::get)
            .collect(Collectors.toUnmodifiableMap(LoadScenario::scenarioId, Function.identity()));
  }

  Optional<LoadScenario> find(String scenarioId) {
    return Optional.ofNullable(scenarios.get(scenarioId));
  }
}
