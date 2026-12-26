package lab.traffic.subscription.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Optional;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.contract.model.ValidationResult;
import org.junit.jupiter.api.Test;

class SettingsValidatorTest {

  private final SettingsValidator validator = new SettingsValidator(new ScenarioManifest());

  @Test
  void rejectsNullRunSettingsAndNullStrategy() {
    assertThat(validator.validate(null).getValid()).isFalse();

    RunSettings withoutStrategy =
        new RunSettings(
            "2026-12-13.1",
            null,
            Map.of(),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    ValidationResult result = validator.validate(withoutStrategy);
    assertThat(result.getValid()).isFalse();
    assertThat(result.getErrors()).extracting("field").contains("strategy");
  }

  @Test
  void rejectsUnknownAxisAndStrategy() {
    RunSettings unknownAxis =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("unknown-axis", "direct-db"),
            Map.of(),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    assertThat(validator.validate(unknownAxis).getErrors())
        .extracting("field")
        .contains("strategy.axisId");

    RunSettings unknownStrategy =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "unknown-strategy"),
            Map.of(),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    assertThat(validator.validate(unknownStrategy).getErrors())
        .extracting("field")
        .contains("strategy.strategyId");
  }

  @Test
  void rejectsInvalidNumericBoundsAndCrossFieldRelations() {
    RunSettings invalid =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "kafka"),
            Map.of(
                "totalShares", 0,
                "maxSharesPerUser", 0,
                "normalRps", 300,
                "peakRps", 200,
                "surgeStartBeforeDeadlineSeconds", 60,
                "deadlineSeconds", 60),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));

    ValidationResult result = validator.validate(invalid);

    assertThat(result.getValid()).isFalse();
    assertThat(result.getErrors())
        .extracting("field")
        .containsExactlyInAnyOrder(
            "totalShares", "maxSharesPerUser", "peakRps", "surgeStartBeforeDeadlineSeconds");
  }

  @Test
  void acceptsValidSettingsIncludingNumericStrings() {
    RunSettings valid =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "direct-db"),
            Map.of(
                "totalShares", "10000",
                "maxSharesPerUser", 100,
                "normalRps", 50,
                "peakRps", 500,
                "surgeStartBeforeDeadlineSeconds", 20,
                "deadlineSeconds", 60),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));

    ValidationResult result = validator.validate(valid);

    assertThat(result.getValid()).isTrue();
    assertThat(result.getErrors()).isEmpty();

    RunSettings nullMapAndBlankStrings =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "direct-db"),
            null,
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    assertThat(validator.validate(nullMapAndBlankStrings).getValid()).isTrue();

    RunSettings invalidStringNumbers =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "direct-db"),
            Map.of("totalShares", " ", "maxSharesPerUser", "not-a-number"),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    assertThat(validator.validate(invalidStringNumbers).getValid()).isTrue();

    ScenarioManifest emptyManifest = org.mockito.Mockito.mock(ScenarioManifest.class);
    org.mockito.Mockito.when(emptyManifest.find()).thenReturn(Optional.empty());
    SettingsValidator withoutManifest = new SettingsValidator(emptyManifest);
    assertThat(withoutManifest.validate(valid).getValid()).isTrue();
  }
}
