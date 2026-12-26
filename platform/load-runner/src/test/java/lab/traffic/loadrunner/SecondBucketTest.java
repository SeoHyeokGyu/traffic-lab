package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;

import lab.traffic.loadrunner.api.Outcome;
import org.junit.jupiter.api.Test;

class SecondBucketTest {

  @Test
  void emptyBucketReturnsZeroes() {
    SecondBucket bucket = new SecondBucket();

    SecondBucket.BucketSnapshot snapshot = bucket.snapshotAndReset();

    assertThat(snapshot.success()).isZero();
    assertThat(snapshot.rejected()).isZero();
    assertThat(snapshot.contention()).isZero();
    assertThat(snapshot.failure()).isZero();
    assertThat(snapshot.p50()).isZero();
    assertThat(snapshot.p95()).isZero();
    assertThat(snapshot.p99()).isZero();
    assertThat(snapshot.activeVirtualUsers()).isZero();
    assertThat(snapshot.scenarioMetrics()).isEmpty();
  }

  @Test
  void aggregatesOutcomesPercentilesAndResetsAfterSnapshot() {
    SecondBucket bucket = new SecondBucket();
    bucket.setActiveUsers(12);
    bucket.recordScenarioMetric("customRate", 42.5);
    for (int i = 1; i <= 100; i++) {
      Outcome outcome =
          switch (i % 4) {
            case 0 -> Outcome.FAILURE;
            case 1 -> Outcome.SUCCESS;
            case 2 -> Outcome.REJECTED;
            default -> Outcome.CONTENTION;
          };
      bucket.recordPrimary(outcome, i);
    }

    SecondBucket.BucketSnapshot first = bucket.snapshotAndReset();

    assertThat(first.success()).isEqualTo(25);
    assertThat(first.rejected()).isEqualTo(25);
    assertThat(first.contention()).isEqualTo(25);
    assertThat(first.failure()).isEqualTo(25);
    assertThat(first.p50()).isEqualTo(50.0);
    assertThat(first.p95()).isEqualTo(95.0);
    assertThat(first.p99()).isEqualTo(99.0);
    assertThat(first.activeVirtualUsers()).isEqualTo(12);
    assertThat(first.scenarioMetrics()).containsEntry("customRate", 42.5);

    SecondBucket.BucketSnapshot second = bucket.snapshotAndReset();
    assertThat(second.success()).isZero();
    assertThat(second.rejected()).isZero();
    assertThat(second.contention()).isZero();
    assertThat(second.failure()).isZero();
    assertThat(second.p50()).isZero();
    assertThat(second.scenarioMetrics()).isEmpty();
  }
}
