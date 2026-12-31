package lab.traffic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.context.annotation.Bean;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 서버가 쓰는 라우트 설정(config-repo/gateway.yml)을 그대로 읽어 연결 제한이 ticketing 라우트에만, 연결에만 걸리는지 본다
 * (docs/design/overload-recovery.md §3).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      // 모듈의 application.yml 은 Config 서버를 찾으므로 읽지 않는다.
      "spring.config.location=file:../../infra/config-repo/gateway.yml",
      "spring.cloud.config.enabled=false",
      "eureka.client.enabled=false",
      "spring.cloud.loadbalancer.cache.enabled=false",
      // 다른 라우트의 요청은 30초 동안 연결 중이라 끝날 때 기다리지 않는다.
      "server.shutdown=immediate"
    })
class TicketingConnectTimeoutTest {

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);

  /** 문서용 주소(RFC 5737)라 연결 요청에 아무도 답하지 않는다. */
  private static final String UNANSWERING = "192.0.2.1";

  private static final Duration LONGER_THAN_TIMEOUT = CONNECT_TIMEOUT.plusMillis(1500);

  private static final String LOOPBACK = InetAddress.getLoopbackAddress().getHostAddress();

  private static final Map<String, ServiceInstance> INSTANCES = new ConcurrentHashMap<>();
  private static HttpServer slow;

  private final HttpClient client = HttpClient.newHttpClient();

  @Autowired private HttpClientProperties httpClientProperties;
  @Autowired private GatewayProperties gatewayProperties;

  @Value("${local.server.port}")
  private int port;

  @BeforeAll
  static void startSlowTarget() throws IOException {
    slow = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    slow.createContext(
        "/",
        exchange -> {
          try {
            Thread.sleep(LONGER_THAN_TIMEOUT);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    slow.start();
  }

  @AfterAll
  static void stopSlowTarget() {
    slow.stop(0);
  }

  @Test
  void ticketingGivesUpConnectingAfterTwoSeconds() {
    register("ticketing-service", UNANSWERING, 8080);

    long start = System.nanoTime();
    var response = get("/ticketing/seats").orTimeout(15, TimeUnit.SECONDS).join();
    var elapsed = Duration.ofNanos(System.nanoTime() - start);

    assertThat(response.statusCode()).isEqualTo(500);
    // 바로 거절돼도 500 이므로 걸린 시간까지 본다. 위쪽은 느린 러너의 첫 요청을 견디면서 기본값 30초와 갈리면 된다.
    assertThat(elapsed).isBetween(CONNECT_TIMEOUT.minusMillis(200), Duration.ofSeconds(8));
  }

  @Test
  void ticketingWaitsForSlowResponses() {
    register("ticketing-service", LOOPBACK, slow.getAddress().getPort());

    var response = get("/ticketing/seats").orTimeout(15, TimeUnit.SECONDS).join();

    assertThat(response.statusCode()).isEqualTo(200);
  }

  @Test
  void otherRoutesKeepConnecting() throws InterruptedException {
    register("sample-service", UNANSWERING, 8080);
    register("subscription-service", UNANSWERING, 8080);

    var sample = get("/sample/hello");
    var subscription = get("/subscription/offerings");
    Thread.sleep(LONGER_THAN_TIMEOUT);

    assertThat(sample).isNotDone();
    assertThat(subscription).isNotDone();
  }

  /** 위의 시험은 몇 초짜리 제한만 잡는다. 더 긴 제한이 들어와도 알 수 있게 설정을 본다. */
  @Test
  void noOtherTimeoutIsConfigured() {
    assertThat(httpClientProperties.getConnectTimeout()).isNull();
    assertThat(httpClientProperties.getResponseTimeout()).isNull();
    assertThat(gatewayProperties.getRoutes())
        .extracting(RouteDefinition::getId, route -> route.getMetadata().keySet())
        .containsExactlyInAnyOrder(
            tuple("sample", Set.of()),
            tuple("ticketing", Set.of("connect-timeout")),
            tuple("subscription", Set.of()));
  }

  private CompletableFuture<HttpResponse<Void>> get(String path) {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
    return client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
  }

  private static void register(String service, String host, int port) {
    INSTANCES.put(service, new DefaultServiceInstance(service + "-1", service, host, port, false));
  }

  @TestConfiguration
  static class Discovery {

    @Bean
    ReactiveDiscoveryClient testDiscoveryClient() {
      return new ReactiveDiscoveryClient() {
        @Override
        public String description() {
          return "test";
        }

        @Override
        public Flux<ServiceInstance> getInstances(String serviceId) {
          return Mono.justOrEmpty(INSTANCES.get(serviceId)).flux();
        }

        @Override
        public Flux<String> getServices() {
          return Flux.fromIterable(INSTANCES.keySet());
        }
      };
    }
  }
}
