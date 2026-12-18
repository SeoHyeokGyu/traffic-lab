package lab.traffic.contract;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import lab.traffic.contract.model.Manifest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 예시 manifest 가 계약 스키마에 맞는지 본다. 모르는 필드나 빠진 필수 값이 있으면 실패한다. */
class ExampleManifestTest {

  private static final Path EXAMPLES = Path.of("src/main/openapi/examples");

  private final JsonMapper mapper =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  static Stream<Path> manifests() throws IOException {
    return Files.list(EXAMPLES).filter(path -> path.toString().endsWith("-manifest.json")).sorted();
  }

  @ParameterizedTest
  @MethodSource("manifests")
  void exampleMatchesContract(Path path) {
    var manifest = mapper.readValue(path.toFile(), Manifest.class);

    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(factory.getValidator().validate(manifest)).isEmpty();
    }
    assertThat(manifest.getContractVersion()).isEqualTo("0.2");
    assertThat(manifest.getAxes())
        .allSatisfy(
            axis ->
                assertThat(axis.getStrategies())
                    .anyMatch(strategy -> strategy.getId().equals(axis.getFixedStrategyId())));
  }
}
