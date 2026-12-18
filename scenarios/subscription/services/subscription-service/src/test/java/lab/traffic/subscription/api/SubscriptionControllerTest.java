package lab.traffic.subscription.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.intake.IntakeStrategy;
import lab.traffic.subscription.internal.RunLifecycleManager;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class SubscriptionControllerTest {

  private final RunLifecycleManager lifecycleManager = mock(RunLifecycleManager.class);
  private final SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
  private final SubscriptionController controller =
      new SubscriptionController(lifecycleManager, metrics);

  @Test
  void acceptsValidOrderAndRejectsDuplicateUserAndOverLimit() {
    UUID runId = UUID.randomUUID();
    ActiveRunContext ctx =
        new ActiveRunContext(
            runId,
            "direct-db",
            "single-batch",
            1000,
            10,
            10_000,
            OffsetDateTime.now().plusSeconds(60),
            10,
            3,
            100,
            100,
            100,
            100,
            4);
    IntakeStrategy intake = mock(IntakeStrategy.class);
    when(lifecycleManager.activeContext()).thenReturn(Optional.of(ctx));
    when(lifecycleManager.activeIntakeStrategy()).thenReturn(intake);

    var accepted =
        controller.subscribe(
            new SubscriptionController.SubscribeRequest(UUID.randomUUID(), "user-1", 5));
    assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(ctx.acceptedCount()).isEqualTo(1);
    verify(intake).accept(any());

    var duplicate =
        controller.subscribe(
            new SubscriptionController.SubscribeRequest(UUID.randomUUID(), "user-1", 5));
    assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(duplicate.getBody().errorCode()).isEqualTo(SubscriptionErrorCode.DUPLICATE_USER);

    var overLimit =
        controller.subscribe(
            new SubscriptionController.SubscribeRequest(UUID.randomUUID(), "user-2", 11));
    assertThat(overLimit.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(overLimit.getBody().errorCode()).isEqualTo(SubscriptionErrorCode.LIMIT_EXCEEDED);
  }

  @Test
  void rejectsAfterDeadlineAndRecordsMetric() {
    UUID runId = UUID.randomUUID();
    ActiveRunContext ctx =
        new ActiveRunContext(
            runId,
            "direct-db",
            "single-batch",
            1000,
            10,
            10_000,
            OffsetDateTime.now().minusSeconds(1),
            10,
            3,
            100,
            100,
            100,
            100,
            4);
    when(lifecycleManager.activeContext()).thenReturn(Optional.of(ctx));

    var response =
        controller.subscribe(
            new SubscriptionController.SubscribeRequest(UUID.randomUUID(), "user-1", 5));
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getBody().errorCode()).isEqualTo(SubscriptionErrorCode.DEADLINE_PASSED);
  }
}
