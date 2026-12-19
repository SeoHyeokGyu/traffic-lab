package lab.traffic.experiment;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.ScenarioSummary;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Eureka DiscoveryClient(또는 설정된 fallback URL)를 통해 대상 서비스의 /internal/scenario/manifest 를 조회한다. */
@Component
public class ScenarioRegistryService {

  private static final List<String> KNOWN_SCENARIO_SERVICES =
      List.of("sample-service", "ticketing-service", "subscription-service", "delivery-service");

  private final ObjectProvider<DiscoveryClient> discoveryClientProvider;
  private final RestClient restClient;
  private final Map<String, String> fallbackUrls;
  private final Map<String, String> scenarioBaseUrls = new ConcurrentHashMap<>();
  private final Map<String, ScenarioDetail> cachedDetails = new ConcurrentHashMap<>();

  public ScenarioRegistryService(
      ObjectProvider<DiscoveryClient> discoveryClientProvider,
      RestClient experimentRestClient,
      @Value("${experiment.scenario-urls.subscription:}") String subscriptionUrl,
      @Value("${experiment.scenario-urls.ticketing:}") String ticketingUrl,
      @Value("${experiment.scenario-urls.sample:}") String sampleUrl) {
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
    for (ScenarioDetail detail : cachedDetails.values()) {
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
    ScenarioDetail detail = cachedDetails.get(scenarioId);
    if (detail != null) {
      return Optional.of(detail);
    }
    String fallback = fallbackUrls.get(scenarioId);
    if (fallback != null && fetchManifest(fallback).isPresent()) {
      return Optional.ofNullable(cachedDetails.get(scenarioId));
    }
    return Optional.empty();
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

  void registerFallback(String scenarioId, String baseUrl) {
    String normalized = trimSlash(baseUrl);
    scenarioBaseUrls.put(scenarioId, normalized);
    fetchManifest(normalized);
  }

  private void refreshFromDiscovery() {
    DiscoveryClient client = discoveryClientProvider.getIfAvailable();
    if (client != null) {
      for (String serviceId : KNOWN_SCENARIO_SERVICES) {
        List<ServiceInstance> instances = client.getInstances(serviceId);
        if (!instances.isEmpty()) {
          String baseUrl = trimSlash(instances.getFirst().getUri().toString());
          fetchManifest(baseUrl);
        }
      }
    }
    for (String baseUrl : fallbackUrls.values()) {
      fetchManifest(baseUrl);
    }
  }

  private Optional<Manifest> fetchManifest(String baseUrl) {
    try {
      Manifest manifest =
          restClient
              .get()
              .uri(baseUrl + "/internal/scenario/manifest")
              .retrieve()
              .body(Manifest.class);
      if (manifest != null) {
        scenarioBaseUrls.put(manifest.getScenarioId(), baseUrl);
        cachedDetails.put(
            manifest.getScenarioId(), new ScenarioDetail(manifest, true, OffsetDateTime.now()));
        return Optional.of(manifest);
      }
    } catch (Exception ignored) {
      // 대상 서비스가 아직 기동 중이거나 내려간 경우 목록에서 제외하거나 비활성 처리
    }
    return Optional.empty();
  }

  private static String trimSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  public static int countStrategies(Manifest manifest) {
    return manifest.getAxes().stream().mapToInt(a -> a.getStrategies().size()).sum();
  }
}
