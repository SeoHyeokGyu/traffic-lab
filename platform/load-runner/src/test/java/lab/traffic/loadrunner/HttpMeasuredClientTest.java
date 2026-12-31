package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import org.junit.jupiter.api.Test;

class HttpMeasuredClientTest {

  @SuppressWarnings("unchecked")
  @Test
  void supportsAllHttpMethodsPathNormalizationAndRequestKinds() throws Exception {
    HttpClient httpClient = mock(HttpClient.class);
    HttpResponse<String> responseWithHeaders = mock(HttpResponse.class);
    when(responseWithHeaders.statusCode()).thenReturn(200);
    when(responseWithHeaders.body()).thenReturn("ok");
    HttpHeaders mockHeaders = mock(HttpHeaders.class);
    when(mockHeaders.map()).thenReturn(Map.of("X-Test", List.of("v1"), "X-Empty", List.of()));
    when(responseWithHeaders.headers()).thenReturn(mockHeaders);

    when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
        .thenReturn(responseWithHeaders);

    SecondBucket bucket = new SecondBucket();
    HttpMeasuredClient client = new HttpMeasuredClient(httpClient, "http://gateway:8080/", bucket);

    LoadResponse getRes =
        client.execute(
            new LoadRequest(
                HttpMethod.GET, "no-leading-slash", Map.of(), null, RequestKind.PRIMARY, null),
            r -> Outcome.SUCCESS);
    assertThat(getRes.statusCode()).isEqualTo(200);
    assertThat(getRes.headers()).containsEntry("X-Test", "v1").containsEntry("X-Empty", "");

    client.execute(
        new LoadRequest(
            HttpMethod.POST,
            "/a",
            Map.of("Content-Type", "application/json"),
            "{}",
            RequestKind.AUXILIARY,
            null),
        r -> Outcome.SUCCESS);
    client.execute(
        new LoadRequest(HttpMethod.PUT, "/b", Map.of(), "{}", RequestKind.PRIMARY, null),
        r -> Outcome.CONTENTION);
    client.execute(
        new LoadRequest(HttpMethod.DELETE, "/c", Map.of(), null, RequestKind.PRIMARY, null),
        r -> Outcome.REJECTED);
    client.execute(
        new LoadRequest(HttpMethod.PATCH, "/d", Map.of(), "{}", RequestKind.PRIMARY, null),
        r -> Outcome.FAILURE);

    SecondBucket.BucketSnapshot snap = bucket.snapshotAndReset();
    assertThat(snap.success()).isEqualTo(1);
    assertThat(snap.contention()).isEqualTo(1);
    assertThat(snap.rejected()).isEqualTo(1);
    assertThat(snap.failure()).isEqualTo(1);
  }

  @Test
  void onlyTheFirstRequestIsMeasuredFromTheScheduledTime() throws Exception {
    SecondBucket bucket = new SecondBucket();
    HttpMeasuredClient client = new HttpMeasuredClient(okHttpClient(), "http://gateway", bucket);

    ScopedValue.where(HttpMeasuredClient.SCHEDULED_START_NANOS, scheduledTenSecondsAgo())
        .run(() -> {
          send(client, RequestKind.PRIMARY);
          assertThat(bucket.snapshotAndReset().p99()).isGreaterThanOrEqualTo(LATE_MILLIS);
          send(client, RequestKind.PRIMARY);
          assertThat(bucket.snapshotAndReset().p99()).isLessThan(LATE_MILLIS / 2);
        });
  }

  @Test
  void auxiliaryFirstRequestUsesUpTheScheduledTime() throws Exception {
    SecondBucket bucket = new SecondBucket();
    HttpMeasuredClient client = new HttpMeasuredClient(okHttpClient(), "http://gateway", bucket);

    ScopedValue.where(HttpMeasuredClient.SCHEDULED_START_NANOS, scheduledTenSecondsAgo())
        .run(() -> {
          send(client, RequestKind.AUXILIARY);
          send(client, RequestKind.PRIMARY);
        });

    SecondBucket.BucketSnapshot snap = bucket.snapshotAndReset();
    assertThat(snap.success()).isEqualTo(1);
    assertThat(snap.p99()).isLessThan(LATE_MILLIS / 2);
  }

  @Test
  void concurrentRequestsOfOneUserUseTheScheduledTimeOnce() throws Exception {
    SecondBucket bucket = new SecondBucket();
    HttpMeasuredClient client = new HttpMeasuredClient(okHttpClient(), "http://gateway", bucket);
    HttpMeasuredClient.ScheduledStart scheduled = scheduledTenSecondsAgo();
    int threads = 20;
    CountDownLatch ready = new CountDownLatch(1);

    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < threads; i++) {
        executor.submit(() -> {
          ready.await();
          ScopedValue.where(HttpMeasuredClient.SCHEDULED_START_NANOS, scheduled)
              .run(() -> send(client, RequestKind.PRIMARY));
          return null;
        });
      }
      ready.countDown();
    }

    SecondBucket.BucketSnapshot snap = bucket.snapshotAndReset();
    assertThat(snap.success()).isEqualTo(threads);
    // 표본 20개: p95 는 19번째, p99 는 가장 큰 값이다. 예정 시각을 쓴 요청이 하나뿐이면 p99 만 크다.
    assertThat(snap.p95()).isLessThan(LATE_MILLIS / 2);
    assertThat(snap.p99()).isGreaterThanOrEqualTo(LATE_MILLIS);
  }

  private static final double LATE_MILLIS = 10_000;

  private static HttpMeasuredClient.ScheduledStart scheduledTenSecondsAgo() {
    return new HttpMeasuredClient.ScheduledStart(System.nanoTime() - 10_000_000_000L);
  }

  @SuppressWarnings("unchecked")
  private static HttpClient okHttpClient() throws Exception {
    HttpClient httpClient = mock(HttpClient.class);
    HttpResponse<String> response = mock(HttpResponse.class);
    HttpHeaders headers = mock(HttpHeaders.class);
    when(headers.map()).thenReturn(Map.of());
    when(response.statusCode()).thenReturn(200);
    when(response.headers()).thenReturn(headers);
    when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response);
    return httpClient;
  }

  private static void send(HttpMeasuredClient client, RequestKind kind) {
    client.execute(
        new LoadRequest(HttpMethod.GET, "/a", Map.of(), null, kind, null), r -> Outcome.SUCCESS);
  }

  @SuppressWarnings("unchecked")
  @Test
  void handlesIoExceptionAndInterruptedExceptionAsTransportFailure() throws Exception {
    HttpClient httpClient = mock(HttpClient.class);
    when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
        .thenThrow(new IOException("network error"))
        .thenThrow(new InterruptedException("interrupted"));

    SecondBucket bucket = new SecondBucket();
    HttpMeasuredClient client = new HttpMeasuredClient(httpClient, "http://gateway:8080", bucket);

    LoadResponse ioRes =
        client.execute(
            new LoadRequest(HttpMethod.GET, "/fail", Map.of(), null, RequestKind.PRIMARY, null),
            r -> r.isTransportError() ? Outcome.FAILURE : Outcome.SUCCESS);
    assertThat(ioRes.isTransportError()).isTrue();

    LoadResponse intRes =
        client.execute(
            new LoadRequest(HttpMethod.GET, "/int", Map.of(), null, RequestKind.PRIMARY, null),
            r -> r.isTransportError() ? Outcome.FAILURE : Outcome.SUCCESS);
    assertThat(intRes.isTransportError()).isTrue();
    assertThat(Thread.interrupted()).isTrue();
    assertThat(bucket.snapshotAndReset().failure()).isEqualTo(2);
  }
}
