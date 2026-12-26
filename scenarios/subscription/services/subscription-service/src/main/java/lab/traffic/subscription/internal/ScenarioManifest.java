package lab.traffic.subscription.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Optional;
import lab.traffic.contract.model.Manifest;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 5.2 공모주 청약 manifest 로더.
 *
 * <p>원본은 계약 모듈의 예시 JSON 이고, 빌드할 때 {@value #RESOURCE} 로 복사된다(build.gradle.kts). 모르는 필드가 있으면 뜨지 않는다.
 */
@Component
class ScenarioManifest {

  static final String RESOURCE = "/scenario/manifest.json";

  private static final JsonMapper MAPPER =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  private final Manifest manifest;

  ScenarioManifest() {
    this(RESOURCE);
  }

  ScenarioManifest(String resource) {
    this.manifest = load(resource);
  }

  Optional<Manifest> find() {
    return Optional.of(manifest);
  }

  private static Manifest load(String resource) {
    try (InputStream in = ScenarioManifest.class.getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalStateException("manifest 가 클래스패스에 없다: " + resource);
      }
      return MAPPER.readValue(in, Manifest.class);
    } catch (IOException e) {
      throw new UncheckedIOException("manifest 를 읽지 못했다: " + resource, e);
    }
  }
}
