package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.ScenarioSummary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;

class ScenarioRegistryServiceTest {

  private static final int REPEATS = 20;
  private static final String TICKETING = "ticketing-service";
  private static final String SUBSCRIPTION = "subscription-service";

  private final AtomicLong now = new AtomicLong();
  private final Map<String, Integer> instancePorts = new ConcurrentHashMap<>();
  private volatile Consumer<String> onDiscovery = serviceId -> {};
  private FakeScenarioServer server;

  @BeforeEach
  void setUp() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    instancePorts.put(TICKETING, server.port());
  }

  @AfterEach
  void tearDown() {
    server.close();
  }

  @Test
  void becomesUnavailableAsSoonAsTheInstanceIsGoneAndKeepsItsAddress() {
    ScenarioRegistryService registry = registry("");
    ScenarioDetail before = registry.getScenario("ticketing").orElseThrow();
    assertThat(before.getAvailable()).isTrue();

    instancePorts.clear();

    assertThat(available(registry)).isFalse();
    assertThat(registry.listScenarios())
        .extracting(ScenarioSummary::getAvailable)
        .containsExactly(false);
    assertThat(registry.resolveServiceBaseUrl("ticketing")).contains(server.baseUrl());
    // 등록된 실험이 같은 객체를 들고 있으므로 고치지 않고 새로 만든다.
    assertThat(before.getAvailable()).isTrue();
  }

  @Test
  void becomesUnavailableOnlyAfterFailingForTheGracePeriod() {
    ScenarioRegistryService registry = registry("");
    ScenarioDetail before = registry.getScenario("ticketing").orElseThrow();
    server.manifestStatus(503);

    advance(Duration.ofMinutes(10));
    assertThat(available(registry)).isTrue();
    advance(Duration.ofSeconds(59));
    assertThat(available(registry)).isTrue();
    advance(Duration.ofSeconds(1));
    ScenarioDetail failed = registry.getScenario("ticketing").orElseThrow();
    assertThat(failed.getAvailable()).isFalse();
    assertThat(failed.getManifestFetchedAt()).isEqualTo(before.getManifestFetchedAt());

    server.manifestStatus(200);
    assertThat(available(registry)).isTrue();
  }

  @Test
  void successBetweenFailuresRestartsTheGracePeriod() {
    ScenarioRegistryService registry = registry("");
    available(registry);
    server.manifestStatus(503);
    available(registry);
    advance(Duration.ofSeconds(50));
    server.manifestStatus(200);
    available(registry);
    advance(Duration.ofSeconds(50));
    server.manifestStatus(503);

    assertThat(available(registry)).isTrue();
  }

  @Test
  void staysUnavailableUntilANewInstanceActuallyAnswers() {
    ScenarioRegistryService registry = registry("");
    available(registry);
    instancePorts.clear();
    assertThat(available(registry)).isFalse();

    server.manifestStatus(503);
    instancePorts.put(TICKETING, server.port());
    assertThat(available(registry)).isFalse();

    server.manifestStatus(200);
    assertThat(available(registry)).isTrue();
  }

  @Test
  void discoveryFailureOfOneServiceNeitherStopsTheOthersNorChangesItsState() {
    ScenarioRegistryService registry = registry("");
    onDiscovery =
        serviceId -> {
          if ("sample-service".equals(serviceId)) {
            throw new IllegalStateException("eureka");
          }
        };
    assertThat(available(registry)).isTrue();

    Consumer<String> failing =
        serviceId -> {
          throw new IllegalStateException("eureka");
        };
    onDiscovery = failing;
    assertThat(available(registry)).isTrue();
    advance(Duration.ofMinutes(10));
    assertThat(available(registry)).isTrue();

    onDiscovery = serviceId -> {};
    instancePorts.clear();
    assertThat(available(registry)).isFalse();
    onDiscovery = failing;
    assertThat(available(registry)).isFalse();
  }

  @Test
  void configuredAddressKeepsAScenarioAvailableWithoutAnInstance() {
    ScenarioRegistryService registry = registry(server.baseUrl());
    assertThat(available(registry)).isTrue();
    instancePorts.clear();
    assertThat(available(registry)).isTrue();

    server.manifestStatus(503);
    assertThat(available(registry)).isTrue();
    advance(Duration.ofSeconds(60));
    assertThat(available(registry)).isFalse();
  }

  @Test
  void scenarioThatWasNeverReadIsNotListed() {
    server.manifestStatus(503);
    ScenarioRegistryService registry = registry("");

    assertThat(registry.listScenarios()).isEmpty();
    assertThat(registry.getScenario("ticketing")).isEmpty();
  }

  @RepeatedTest(REPEATS)
  void lateFailureDoesNotCountAfterANewerSuccess() throws Exception {
    ScenarioRegistryService registry = registry("");
    available(registry);
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicBoolean first = new AtomicBoolean(true);
    server.onManifest(() -> {
      if (first.getAndSet(false)) {
        asked.countDown();
        await(release);
        server.manifestStatus(503);
      }
    });
    advance(Duration.ofSeconds(1));
    Thread slow = Thread.ofVirtual().start(registry::listScenarios);
    await(asked);
    advance(Duration.ofSeconds(1));
    available(registry);
    release.countDown();
    slow.join();

    // 늦은 실패가 첫 실패로 남았다면 여기서 60초가 지난 것으로 센다.
    advance(Duration.ofSeconds(60));
    assertThat(available(registry)).isTrue();
  }

  @RepeatedTest(REPEATS)
  void slowRoundDoesNotRestoreAScenarioThatDisappearedMeanwhile() throws Exception {
    ScenarioRegistryService registry = registry("");
    CountDownLatch passedTicketing = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    blockFirstDiscovery(SUBSCRIPTION, passedTicketing, release);
    Thread slow = Thread.ofVirtual().start(registry::listScenarios);
    await(passedTicketing);
    advance(Duration.ofSeconds(1));
    instancePorts.clear();
    assertThat(available(registry)).isFalse();
    release.countDown();
    slow.join();

    assertThat(registry.cachedScenario("ticketing").orElseThrow().getAvailable()).isFalse();
  }

  @RepeatedTest(REPEATS)
  void lateAbsenceDoesNotHideANewerSuccess() throws Exception {
    ScenarioRegistryService registry = registry("");
    available(registry);
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    instancePorts.clear();
    blockFirstDiscovery(TICKETING, asked, release);
    advance(Duration.ofSeconds(1));
    Thread slow = Thread.ofVirtual().start(registry::listScenarios);
    await(asked);
    advance(Duration.ofSeconds(1));
    instancePorts.put(TICKETING, server.port());
    assertThat(available(registry)).isTrue();
    release.countDown();
    slow.join();

    assertThat(registry.cachedScenario("ticketing").orElseThrow().getAvailable()).isTrue();
  }

  @RepeatedTest(REPEATS)
  void successCountsFromTheAnswerNotFromTheRequest() throws Exception {
    ScenarioRegistryService registry = registry("");
    available(registry);
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    server.onManifest(() -> {
      asked.countDown();
      await(release);
    });
    Thread slow = Thread.ofVirtual().start(registry::listScenarios);
    await(asked);
    advance(Duration.ofSeconds(1));
    instancePorts.clear();
    assertThat(available(registry)).isFalse();
    advance(Duration.ofSeconds(1));
    release.countDown();
    slow.join();

    assertThat(registry.cachedScenario("ticketing").orElseThrow().getAvailable()).isTrue();
  }

  private void blockFirstDiscovery(
      String blockedServiceId, CountDownLatch reached, CountDownLatch release) {
    AtomicBoolean first = new AtomicBoolean(true);
    onDiscovery =
        serviceId -> {
          if (blockedServiceId.equals(serviceId) && first.getAndSet(false)) {
            reached.countDown();
            await(release);
          }
        };
  }

  private ScenarioRegistryService registry(String ticketingUrl) {
    DiscoveryClient discovery = mock(DiscoveryClient.class);
    when(discovery.getInstances(anyString()))
        .thenAnswer(call -> {
          String serviceId = call.getArgument(0);
          // 물어본 때의 목록을 돌려준다. 응답만 늦게 온다.
          Integer port = instancePorts.get(serviceId);
          onDiscovery.accept(serviceId);
          return port == null ? List.of() : List.of(instance(serviceId, port));
        });
    @SuppressWarnings("unchecked")
    ObjectProvider<DiscoveryClient> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(discovery);
    var http =
        ExperimentHttpConfig.restClient(
            ExperimentOrchestratorTest.fastProperties().build(server.baseUrl()));
    return new ScenarioRegistryService(provider, http, "", ticketingUrl, "", now::get);
  }

  private static ServiceInstance instance(String serviceId, int port) {
    return new DefaultServiceInstance(serviceId + "-1", serviceId, "127.0.0.1", port, false);
  }

  private static boolean available(ScenarioRegistryService registry) {
    return registry.getScenario("ticketing").orElseThrow().getAvailable();
  }

  private void advance(Duration duration) {
    now.addAndGet(duration.toNanos());
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
