package lab.traffic;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class InternalPathBlockingFilterTest {

  private final InternalPathBlockingFilter filter = new InternalPathBlockingFilter();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/ticketing/internal/scenario/manifest",
        "/sample/internal/scenario/manifest",
        "/ticketing//internal/scenario/manifest",
        "/ticketing/./internal/scenario/manifest",
        "/ticketing/x/../internal/scenario/manifest",
        "/ticketing/%69nternal/scenario/manifest",
        "/ticketing/INTERNAL/scenario/manifest",
        "/ticketing/internal;v=1/scenario/manifest",
        "/internal/scenario/manifest",
      })
  void blocksScenarioContractPaths(String path) {
    var result = run(path);

    assertThat(result.forwarded()).isFalse();
    assertThat(result.exchange().getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/sample/hello",
        "/ticketing/seats",
        "/ticketing/internals",
        "/ticketing/international"
      })
  void forwardsOtherPaths(String path) {
    assertThat(run(path).forwarded()).isTrue();
  }

  private Result run(String path) {
    var exchange =
        MockServerWebExchange.from(
            MockServerHttpRequest.method(HttpMethod.GET, URI.create(path)).build());
    var forwarded = new AtomicBoolean();
    filter
        .filter(
            exchange,
            ex -> {
              forwarded.set(true);
              return Mono.empty();
            })
        .block();
    return new Result(exchange, forwarded.get());
  }

  private record Result(MockServerWebExchange exchange, boolean forwarded) {}
}
