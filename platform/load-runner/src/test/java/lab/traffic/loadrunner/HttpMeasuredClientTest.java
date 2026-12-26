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
