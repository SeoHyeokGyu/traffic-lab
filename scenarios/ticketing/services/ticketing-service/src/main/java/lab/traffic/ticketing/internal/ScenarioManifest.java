package lab.traffic.ticketing.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import lab.traffic.contract.model.Manifest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 5.1 manifest. 원본은 계약 모듈의 예시 JSON 이고, 빌드할 때 {@value #RESOURCE} 로 복사된다(build.gradle.kts). 모르는 필드가
 * 있으면 뜨지 않는다. 계약과 어긋난 manifest 를 플랫폼에 내보내지 않으려는 것이다.
 */
@Configuration(proxyBeanMethods = false)
class ScenarioManifest {

  static final String RESOURCE = "/scenario/manifest.json";

  private static final JsonMapper MAPPER =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  @Bean
  static Manifest manifest() {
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
