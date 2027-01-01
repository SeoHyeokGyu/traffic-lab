package lab.traffic.experiment;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.ScenarioSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Eureka DiscoveryClient(또는 설정된 fallback URL)를 통해 대상 서비스의 /internal/scenario/manifest 를 조회한다.
 *
 * <p>한 번 읽은 manifest 와 주소는 대상이 사라져도 지우지 않는다. {@code available} 만 조회할 때마다 다시 계산하며, 화면 표시에만 쓴다.
 */
@Slf4j
@Component
public class ScenarioRegistryService {

  private static final List<String> KNOWN_SCENARIO_SERVICES =
      List.of("sample-service", "ticketing-service", "subscription-service", "delivery-service");

  /** 부하를 받는 동안의 시간 초과를 중지로 보지 않는다. 설정 주소 없이 모든 서비스가 응답하지 않을 때의 조회 한 바퀴(약 40초)보다 길다. */
  private static final Duration UNAVAILABLE_AFTER = Duration.ofSeconds(60);

  private final ObjectProvider<DiscoveryClient> discoveryClientProvider;
  private final RestClient restClient;
  private final Map<String, String> fallbackUrls;
  private final LongSupplier nanoTime;
  private final Map<String, String> scenarioBaseUrls = new ConcurrentHashMap<>();
  private final Map<String, ScenarioState> states = new ConcurrentHashMap<>();

  @Autowired
  public ScenarioRegistryService(
      ObjectProvider<DiscoveryClient> discoveryClientProvider,
      RestClient experimentRestClient,
      @Value("${experiment.scenario-urls.subscription:}") String subscriptionUrl,
      @Value("${experiment.scenario-urls.ticketing:}") String ticketingUrl,
      @Value("${experiment.scenario-urls.sample:}") String sampleUrl) {
    this(
        discoveryClientProvider,
        experimentRestClient,
        subscriptionUrl,
        ticketingUrl,
        sampleUrl,
        System::nanoTime);
  }

  /** nanoTime 은 관측의 앞뒤와 실패가 이어진 시간을 재는 시계다. 테스트가 바꿔 끼운다. */
  ScenarioRegistryService(
      ObjectProvider<DiscoveryClient> discoveryClientProvider,
      RestClient experimentRestClient,
      String subscriptionUrl,
      String ticketingUrl,
      String sampleUrl,
      LongSupplier nanoTime) {
    this.nanoTime = nanoTime;
    this.discoveryClientProvider = discoveryClientProvider;
    this.restClient = experimentRestClient;
    Map<String, String> urls = new LinkedHashMap<>();
    if (!subscriptionUrl.isBlank()) urls.put("subscription", trimSlash(subscriptionUrl));
    if (!ticketingUrl.isBlank()) urls.put("ticketing", trimSlash(ticketingUrl));
    if (!sampleUrl.isBlank()) urls.put("sample", trimSlash(sampleUrl));
    this.fallbackUrls = Map.copyOf(urls);
  }

  public List<ScenarioSummary> listScenarios() {
    refreshFromDiscovery();
    List<ScenarioSummary> result = new ArrayList<>();
    for (ScenarioState state : states.values()) {
      ScenarioDetail detail = state.detail();
      Manifest m = detail.getManifest();
      int strategyCount = m.getAxes().stream().mapToInt(a -> a.getStrategies().size()).sum();
      result.add(
          new ScenarioSummary(
              m.getScenarioId(),
              m.getName(),
              m.getSummary(),
              m.getProblemType(),
              strategyCount,
              detail.getAvailable()));
    }
    return result;
  }

  public Optional<ScenarioDetail> getScenario(String scenarioId) {
    refreshFromDiscovery();
    Optional<ScenarioDetail> detail = cachedScenario(scenarioId);
    String fallback = fallbackUrls.get(scenarioId);
    if (detail.isEmpty() && fallback != null) {
      fetchConfigured(scenarioId, fallback);
      return cachedScenario(scenarioId);
    }
    return detail;
  }

  /** 새로 조회하지 않고 지금 아는 값만 돌려준다. */
  Optional<ScenarioDetail> cachedScenario(String scenarioId) {
    return Optional.ofNullable(states.get(scenarioId)).map(ScenarioState::detail);
  }

  public Optional<String> resolveServiceBaseUrl(String scenarioId) {
    String url = scenarioBaseUrls.get(scenarioId);
    if (url != null) {
      return Optional.of(url);
    }
    refreshFromDiscovery();
    url = scenarioBaseUrls.get(scenarioId);
    if (url != null) {
      return Optional.of(url);
    }
    return Optional.ofNullable(fallbackUrls.get(scenarioId));
  }

  private void refreshFromDiscovery() {
    DiscoveryClient client = discoveryClientProvider.getIfAvailable();
    if (client != null) {
      for (String serviceId : KNOWN_SCENARIO_SERVICES) {
        refreshDiscovered(client, serviceId);
      }
    }
    fallbackUrls.forEach(this::fetchConfigured);
  }

  private void refreshDiscovered(DiscoveryClient client, String serviceId) {
    long askedAt = nanoTime.getAsLong();
    List<ServiceInstance> instances;
    try {
      instances = client.getInstances(serviceId);
    } catch (RuntimeException e) {
      // 있는지 없는지 보지 못한 것이라 상태를 바꾸지 않고 다음 서비스를 조회한다.
      log.warn("looking up {} failed: {}", serviceId, e.getMessage());
      return;
    }
    if (instances.isEmpty()) {
      markAbsent(serviceId, askedAt);
      return;
    }
    String baseUrl = trimSlash(instances.getFirst().getUri().toString());
    if (!fetchManifest(baseUrl, serviceId)) {
      // 주소가 바뀌었을 수 있어 서비스 이름으로 시나리오를 찾는다.
      states.forEach((scenarioId, state) -> {
        if (serviceId.equals(state.serviceId())) {
          markFailed(scenarioId, askedAt);
        }
      });
    }
  }

  private void fetchConfigured(String scenarioId, String baseUrl) {
    long startedAt = nanoTime.getAsLong();
    if (!fetchManifest(baseUrl, null)) {
      markFailed(scenarioId, startedAt);
    }
  }

  private boolean fetchManifest(String baseUrl, String serviceId) {
    try {
      Manifest manifest =
          restClient
              .get()
              .uri(baseUrl + "/internal/scenario/manifest")
              .retrieve()
              .body(Manifest.class);
      if (manifest != null) {
        markFetched(manifest, baseUrl, serviceId, nanoTime.getAsLong());
        return true;
      }
    } catch (Exception e) {
      // 기동 중이거나 내려갔거나 부하로 늦은 경우다. 사용 가능 여부는 부른 쪽이 실패로 적는다.
      log.debug("fetching manifest from {} failed: {}", baseUrl, e.getMessage());
    }
    return false;
  }

  private void markFetched(Manifest manifest, String baseUrl, String serviceId, long at) {
    update(
        manifest.getScenarioId(),
        previous -> {
          if (previous != null && isBefore(at, previous.fetchedAt())) {
            return previous;
          }
          scenarioBaseUrls.put(manifest.getScenarioId(), baseUrl);
          boolean outdated = previous != null && isBefore(at, previous.observedAt());
          boolean available = !outdated || previous.detail().getAvailable();
          return new ScenarioState(
              new ScenarioDetail(manifest, available, OffsetDateTime.now()),
              serviceId == null && previous != null ? previous.serviceId() : serviceId,
              at,
              outdated ? previous.observedAt() : at,
              outdated ? previous.failingSince() : null);
        });
  }

  /** 등록된 인스턴스가 없다. 설정 주소가 있으면 그 주소의 결과로만 판단한다. */
  private void markAbsent(String serviceId, long at) {
    for (String scenarioId : states.keySet()) {
      update(
          scenarioId,
          state ->
              !serviceId.equals(state.serviceId())
                      || fallbackUrls.containsKey(scenarioId)
                      || isBefore(at, state.observedAt())
                  ? state
                  : state.observed(false, at, null));
    }
  }

  /** 주소는 있는데 manifest 를 받지 못했다. at 은 시도를 시작한 때라, 그 뒤에 다른 조회가 성공했으면 버려진다. */
  private void markFailed(String scenarioId, long at) {
    update(
        scenarioId,
        state -> {
          if (state == null || isBefore(at, state.observedAt())) {
            return state;
          }
          if (!state.detail().getAvailable()) {
            return state.observed(false, at, null);
          }
          long since = state.failingSince() == null ? at : state.failingSince();
          boolean available = at - since < UNAVAILABLE_AFTER.toNanos();
          return state.observed(available, at, available ? since : null);
        });
  }

  private void update(String scenarioId, UnaryOperator<ScenarioState> change) {
    states.compute(
        scenarioId,
        (id, previous) -> {
          ScenarioState next = change.apply(previous);
          if (previous != null
              && !previous.detail().getAvailable().equals(next.detail().getAvailable())) {
            log.warn("scenario {} available: {}", id, next.detail().getAvailable());
          }
          return next;
        });
  }

  /** {@link System#nanoTime()} 은 넘칠 수 있어 빼서 비교한다. */
  private static boolean isBefore(long left, long right) {
    return left - right < 0;
  }

  private static String trimSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  public static int countStrategies(Manifest manifest) {
    return manifest.getAxes().stream().mapToInt(a -> a.getStrategies().size()).sum();
  }

  /**
   * 시나리오 하나에 대해 지금까지 본 것. 조회가 겹칠 수 있어 더 새로운 관측이 있으면 늦게 도착한 결과를 버린다.
   *
   * @param serviceId 이 시나리오를 찾은 Eureka 서비스 이름. 설정 주소로만 찾았으면 null
   * @param fetchedAt 마지막으로 manifest 를 받은 때
   * @param observedAt 마지막 관측(성공 · 실패 · 없음)의 때
   * @param failingSince 이어지고 있는 실패의 첫 시도. 실패 중이 아니면 null
   */
  private record ScenarioState(
      ScenarioDetail detail, String serviceId, long fetchedAt, long observedAt, Long failingSince) {

    ScenarioState observed(boolean available, long at, Long failingSince) {
      // 등록된 실험이 같은 객체를 들고 있으므로 고치지 않고 새로 만든다.
      ScenarioDetail next =
          new ScenarioDetail(detail.getManifest(), available, detail.getManifestFetchedAt());
      return new ScenarioState(next, serviceId, fetchedAt, at, failingSince);
    }
  }
}
