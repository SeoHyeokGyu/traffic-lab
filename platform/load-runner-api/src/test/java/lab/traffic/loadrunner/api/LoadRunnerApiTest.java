package lab.traffic.loadrunner.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LoadRunnerApiTest {

    @Test
    void loadRequestFactoriesAndDefensiveCopy() {
        var getReq = LoadRequest.get("/ticketing/seats");
        assertEquals(HttpMethod.GET, getReq.method());
        assertEquals("/ticketing/seats", getReq.path());
        assertEquals(RequestKind.PRIMARY, getReq.kind());
        assertNull(getReq.body());

        var postReq = LoadRequest.post("/ticketing/seats/A-1/hold", "{\"user\":\"u1\"}");
        assertEquals(HttpMethod.POST, postReq.method());
        assertEquals(RequestKind.PRIMARY, postReq.kind());
        assertEquals("{\"user\":\"u1\"}", postReq.body());

        var auxReq = LoadRequest.auxiliary(HttpMethod.GET, "/ticketing/queue/123", "queue-poll");
        assertEquals(RequestKind.AUXILIARY, auxReq.kind());
        assertEquals("queue-poll", auxReq.tag());

        var mutableHeaders = new HashMap<String, String>();
        mutableHeaders.put("X-Test", "1");
        var customReq = new LoadRequest(HttpMethod.GET, "/x", mutableHeaders, null, RequestKind.PRIMARY, null);
        mutableHeaders.put("X-Test", "2");
        assertEquals("1", customReq.headers().get("X-Test"));
        assertThrows(UnsupportedOperationException.class, () -> customReq.headers().put("A", "B"));
    }

    @Test
    void responseClassifierByHttpStatus() {
        var classifier = ResponseClassifier.byHttpStatus();

        assertEquals(Outcome.SUCCESS, classifier.classify(LoadResponse.of(200, Map.of(), "ok")));
        assertEquals(Outcome.SUCCESS, classifier.classify(LoadResponse.of(201, Map.of(), "created")));
        assertEquals(Outcome.REJECTED, classifier.classify(LoadResponse.of(429, Map.of(), "rate limit")));
        assertEquals(Outcome.REJECTED, classifier.classify(LoadResponse.of(403, Map.of(), "forbidden")));
        assertEquals(Outcome.CONTENTION, classifier.classify(LoadResponse.of(409, Map.of(), "lock timeout")));
        assertEquals(Outcome.FAILURE, classifier.classify(LoadResponse.of(503, Map.of(), "unavailable")));

        var transportErr = LoadResponse.transportFailure(new IOException("connection reset"));
        assertTrue(transportErr.isTransportError());
        assertEquals(Outcome.FAILURE, classifier.classify(transportErr));
        assertFalse(LoadResponse.of(200, null, null).isTransportError());
    }
}
