package com.abdullah.neowatch.config;

import com.abdullah.neowatch.client.NasaClient;
import com.abdullah.neowatch.service.AsteroidService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;

// The filters must recognise every spelling of a path that Spring routes to a controller.
// Runs on the real embedded server and writes the request line by hand, because MockMvc and
// HTTP client libraries can normalise a path before the application sees it. NASA and the
// database are never reached: both beans behind the controllers are mocks.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "nasa.api.key=test-key",
        "spring.datasource.url=jdbc:h2:mem:neowatch-paths;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.show-sql=false",
        "spring.cache.type=none",
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=6379",
        "spring.data.redis.password=",
        "app.ingest-key=" + FilterPathMatchingTest.KEY,
        "app.allowed-origins=" + FilterPathMatchingTest.ORIGIN,
        "app.trust-proxy-headers=true", // lets each test be its own client with its own budget
})
class FilterPathMatchingTest {

    static final String KEY = "test-ingest-key";
    static final String ORIGIN = "https://frontend.example";

    private static final String ORIGIN_HEADER = "Origin: " + ORIGIN;
    private static final int STRICT_LIMIT = 10;
    private static final int API_LIMIT = 120;

    @LocalServerPort
    private int port;
    @MockitoBean
    private AsteroidService asteroidService;
    @MockitoBean
    private NasaClient nasaClient;

    private final String clientIp = UUID.randomUUID().toString();

    @ParameterizedTest
    @ValueSource(strings = {
            "POST /ingest", "POST /ingest?x=1", "POST /ingest;x=1", "POST /ingest;", "POST /%69ngest",
            "POST /%69%6e%67%65%73%74", "POST /%69ngest;x=1",
            "POST http://localhost/ingest", "POST http://localhost/%69ngest;x=1",
            "GET /test-nasa", "GET /test-nasa?x=1", "GET /test-nasa;x=1", "GET /test-nasa;", "GET /%74est-nasa",
            "GET /test%2Dnasa", "GET /%74est-nasa;x=1", "HEAD /test-nasa;x=1",
            "GET http://localhost/test-nasa",
    })
    void everySpellingThatRoutesNeedsTheKeyAndCountsAgainstTheStrictLimit(String target) throws IOException {
        assertEquals(401, status(send(target, null)));
        verifyNoInteractions(asteroidService, nasaClient);

        for (int i = 1; i < STRICT_LIMIT; i++) {
            assertEquals(200, status(send(target, KEY)), "should route to the controller");
        }
        assertEquals(429, status(send(target, KEY)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/ingest/", "//ingest", "/ingest//", "/INGEST", "/Ingest", "/%49ngest", "/ingest%2F", "/%2Fingest",
            "/ingest%252F", "/%2569ngest", "/ingest%3Bx=1", "/ingest%20", "/ingest%00", "/ingest.json", "/./ingest",
            "/x/../ingest", "/x/..;/ingest", "/%2e/ingest", "/ingest/.", "/\\ingest", "/ingest;/",
            "/;x=1/ingest", "http://localhost//ingest",
            "/test-nasa/", "//test-nasa", "/test-nasa//", "/TEST-NASA", "/Test-Nasa", "/test-nasa%2F",
            "/%2Ftest-nasa", "/test-nasa%3Bx=1", "/test-nasa.json", "/./test-nasa", "/x/../test-nasa",
            "/x/..;/test-nasa", "/test-nasa;/", "/;x=1/test-nasa",
    })
    void otherSpellingsNeverReachAController(String path) throws IOException {
        String method = path.toLowerCase().contains("nasa") ? "GET " : "POST ";

        // With and without the key, so a 401 can't hide a spelling that does route
        for (String key : new String[]{null, KEY}) {
            int status = status(send(method + path, key));
            assertTrue(status == 400 || status == 401 || status == 404, path + " returned " + status);
        }
        verifyNoInteractions(asteroidService, nasaClient);
    }

    @Test
    void spellingsShareOneStrictBudget() throws IOException {
        for (int i = 0; i < STRICT_LIMIT; i++) {
            assertEquals(200, status(send("POST /ingest;x=" + i, KEY)));
        }
        assertEquals(429, status(send("POST /ingest", KEY)));
        assertEquals(429, status(send("GET /%74est-nasa", KEY)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/neo/dashboard", "/api;x=1/neo/dashboard", "/%61pi/neo/dashboard",
            "/api/neo;x=1/dashboard", "/api/neo/%64ashboard", "http://localhost/api/neo/dashboard",
    })
    void everySpellingOfAnApiPathCountsAgainstTheGeneralLimit(String path) throws IOException {
        assertEquals(200, status(send("GET " + path, null)), "should route to the controller");
        for (int i = 1; i < API_LIMIT; i++) {
            send("GET /api/neo/dashboard", null);
        }
        assertEquals(429, status(send("GET " + path, null)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/ingest", "/ingest;x=1", "/%69ngest"})
    void preflightNeedsNoKeyAndAllowsOnlyPost(String path) throws IOException {
        String post = send("OPTIONS " + path, null, "Access-Control-Request-Method: POST", ORIGIN_HEADER);
        assertEquals(200, status(post));
        assertHasCorsHeader(post);
        assertEquals(403, status(send("OPTIONS " + path, null, "Access-Control-Request-Method: GET", ORIGIN_HEADER)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/test-nasa", "/test-nasa;x=1", "/%61pi/neo/dashboard", "/ingest/"})
    void preflightAllowsNoPostElsewhere(String path) throws IOException {
        assertEquals(403, status(send("OPTIONS " + path, null, "Access-Control-Request-Method: POST", ORIGIN_HEADER)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/ingest", "/ingest;x=1", "/%69ngest"})
    void rejectionsCarryCorsHeadersAndTheLimitAppliesBeforeTheKey(String path) throws IOException {
        for (int i = 0; i < STRICT_LIMIT; i++) {
            String rejected = send("POST " + path, "wrong", ORIGIN_HEADER);
            assertEquals(401, status(rejected));
            assertHasCorsHeader(rejected);
        }
        String limited = send("POST " + path, "wrong", ORIGIN_HEADER);
        assertEquals(429, status(limited));
        assertHasCorsHeader(limited);
    }

    private void assertHasCorsHeader(String response) {
        assertTrue(response.contains("Access-Control-Allow-Origin: " + ORIGIN), response);
    }

    private int status(String response) {
        return Integer.parseInt(response.split(" ", 3)[1]);
    }

    private String send(String methodAndTarget, String key, String... headers) throws IOException {
        StringBuilder request = new StringBuilder(methodAndTarget).append(" HTTP/1.1\r\n")
                .append("Host: localhost\r\nConnection: close\r\nContent-Length: 0\r\n")
                .append("X-Forwarded-For: ").append(clientIp).append("\r\n");
        if (key != null) {
            request.append("X-Ingest-Key: ").append(key).append("\r\n");
        }
        for (String header : headers) {
            request.append(header).append("\r\n");
        }
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(request.append("\r\n").toString().getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
