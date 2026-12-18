package lab.traffic.delivery.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import lab.traffic.contract.model.Manifest;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 5.3 manifest. 원본은 계약 모듈의 예시 JSON 이고, 빌드할 때 {@value #RESOURCE} 로 복사된다(build.gradle.kts,
 * ticketing-service 와 같은 방식).
 */
final class ScenarioManifest {

  static final String RESOURCE = "/scenario/manifest.json";

  private static final JsonMapper MAPPER =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  private ScenarioManifest() {}

  static Manifest load() {
    try (InputStream in = ScenarioManifest.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("manifest 가 클래스패스에 없다: " + RESOURCE);
      }
      return MAPPER.readValue(in, Manifest.class);
    } catch (IOException e) {
      throw new UncheckedIOException("manifest 를 읽지 못했다: " + RESOURCE, e);
    }
  }
}
