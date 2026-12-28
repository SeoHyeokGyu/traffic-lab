package lab.traffic.subscription.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.subscription.allocation.SingleBatchAllocationStrategy;
import lab.traffic.subscription.intake.DirectDbIntakeStrategy;
import lab.traffic.subscription.intake.InMemoryBatchIntakeStrategy;
import lab.traffic.subscription.intake.KafkaIntakeStrategy;
import lab.traffic.subscription.intake.KafkaSubscriptionConsumer;
import lab.traffic.subscription.intake.RedisStreamIntakeStrategy;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lab.traffic.subscription.persistence.VerificationQueryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.databind.json.JsonMapper;

class SubscriptionScenarioHttpTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private MockMvc mockMvc;

  @SuppressWarnings("unchecked")
  @BeforeEach
  void setUp() {
    SubscriptionRepository subscriptionRepository = mock(SubscriptionRepository.class);
    VerificationQueryRepository verificationQueryRepository =
        mock(VerificationQueryRepository.class);
    when(verificationQueryRepository.countSaved(any())).thenReturn(0L);
    when(verificationQueryRepository.countDuplicateUsers(any())).thenReturn(0L);
    when(verificationQueryRepository.countAfterDeadline(any(), any())).thenReturn(0L);
    when(verificationQueryRepository.sumRequestedQuantity(any())).thenReturn(0L);
    when(verificationQueryRepository.sumAllocatedShares(any())).thenReturn(0L);

    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());

    ObjectProvider<KafkaTemplate<String, String>> kafkaProvider = mock(ObjectProvider.class);
    KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
    when(kafkaProvider.getIfAvailable()).thenReturn(kafkaTemplate);
    KafkaSubscriptionConsumer kafkaConsumer =
        new KafkaSubscriptionConsumer(subscriptionRepository, metrics);

    ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
    StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
    when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
    when(redisTemplate.opsForStream()).thenReturn(streamOps);
    when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
        .thenAnswer(
            inv -> {
              try {
                Thread.sleep(10);
              } catch (InterruptedException ignored) {
                // reset() 인터럽트 시 소비 루프가 정상 종료되도록 빈 목록을 반환한다.
              }
              return List.of();
            });

    RunLifecycleManager lifecycleManager =
        new RunLifecycleManager(
            List.of(
                new DirectDbIntakeStrategy(subscriptionRepository, metrics),
                new KafkaIntakeStrategy(kafkaProvider, kafkaConsumer),
                new RedisStreamIntakeStrategy(redisProvider, subscriptionRepository, metrics),
                new InMemoryBatchIntakeStrategy(subscriptionRepository, metrics)),
            List.of(new SingleBatchAllocationStrategy(subscriptionRepository, metrics)),
            new ScenarioManifest(),
            new SubscriptionVerifier(verificationQueryRepository),
            subscriptionRepository,
            metrics);

    SubscriptionScenarioController controller =
        new SubscriptionScenarioController(
            new ScenarioManifest(),
            new SettingsValidator(new ScenarioManifest()),
            lifecycleManager);

    mockMvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new ProblemDetailsAdvice())
            .build();
  }

  @RestControllerAdvice
  private static class ProblemDetailsAdvice extends ResponseEntityExceptionHandler {}

  @Test
  void runsAllFourIntakeStrategiesSequentiallyOverHttpWithoutConflict() throws Exception {
    for (String strategyId : List.of("direct-db", "kafka", "redis-stream", "in-memory-batch")) {
      UUID runId = UUID.randomUUID();
      String body =
          MAPPER.writeValueAsString(
              new RunSettings(
                  "2026-12-13.1",
                  new StrategySelection("intake", strategyId),
                  Map.of("totalShares", 1000, "maxSharesPerUser", 50, "deadlineSeconds", 60),
                  new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10)));

      mockMvc
          .perform(
              post("/internal/scenario/runs/{runId}/prepare", runId)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isAccepted());

      awaitPhaseSucceeded(runId, "prepare");

      // 활성 실험이 점유 중일 때 다른 runId 요청은 409 ProblemDetail(점유 중 runId + 단계 정보)을 반환해야 한다.
      mockMvc
          .perform(
              post("/internal/scenario/runs/{runId}/prepare", UUID.randomUUID())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.status").value(409))
          .andExpect(jsonPath("$.detail", containsString("점유 중 runId: " + runId)))
          .andExpect(jsonPath("$.detail", containsString("PREPARE=SUCCEEDED")));

      mockMvc
          .perform(post("/internal/scenario/runs/{runId}/postprocess", runId))
          .andExpect(status().isAccepted());
      awaitPhaseSucceeded(runId, "postprocess");

      mockMvc
          .perform(post("/internal/scenario/runs/{runId}/verify", runId))
          .andExpect(status().isAccepted());
      awaitPhaseSucceeded(runId, "verify");

      mockMvc
          .perform(post("/internal/scenario/runs/{runId}/reset", runId))
          .andExpect(status().isAccepted());
      awaitPhaseSucceeded(runId, "reset");
    }
  }

  @Test
  void applicationYmlEnablesProblemDetails() throws Exception {
    String yml =
        new ClassPathResource("application.yml").getContentAsString(StandardCharsets.UTF_8);
    assertThat(yml).contains("problemdetails:").contains("enabled: true");
  }

  private void awaitPhaseSucceeded(UUID runId, String phase) throws Exception {
    long deadline = System.currentTimeMillis() + 3000;
    while (System.currentTimeMillis() < deadline) {
      String response =
          mockMvc
              .perform(get("/internal/scenario/runs/{runId}/{phase}", runId, phase))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      if (response.contains("\"state\":\"SUCCEEDED\"")) {
        return;
      }
      Thread.sleep(20);
    }
    mockMvc
        .perform(get("/internal/scenario/runs/{runId}/{phase}", runId, phase))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("SUCCEEDED"));
  }
}
