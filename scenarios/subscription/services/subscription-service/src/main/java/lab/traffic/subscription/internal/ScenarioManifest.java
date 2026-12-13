package lab.traffic.subscription.internal;

import java.util.Optional;
import lab.traffic.contract.model.Manifest;
import org.springframework.stereotype.Component;

/**
 * 5.2 공모주 청약 manifest 로더.
 *
 * <p>// TODO: platform/scenario-contract/src/main/openapi/examples/subscription-manifest.json 추가 후
 * 클래스패스(/scenario/manifest.json)에서 읽도록 구현한다.
 */
@Component
class ScenarioManifest {

  Optional<Manifest> find() {
    return Optional.empty();
  }
}
