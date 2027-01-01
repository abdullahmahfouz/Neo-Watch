package com.abdullah.neowatch.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class IngestKeyFilterTest {

    private MockFilterChain run(String key, String path, String headerValue, MockHttpServletResponse response)
            throws Exception {
        IngestKeyFilter filter = new IngestKeyFilter();
        ReflectionTestUtils.setField(filter, "ingestKey", key);
        MockHttpServletRequest request = new MockHttpServletRequest("/ingest".equals(path) ? "POST" : "GET", path);
        if (headerValue != null) {
            request.addHeader("X-Ingest-Key", headerValue);
        }
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return chain;
    }

    @Test
    void rejectsTestNasaWithoutTheKeyOnceAKeyIsConfigured() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = run("secret", "/test-nasa", null, response);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void rejectsIngestWithTheWrongKey() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = run("secret", "/ingest", "nope", response);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void letsIngestThroughWithTheRightKey() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = run("secret", "/ingest", "secret", response);

        assertNotNull(chain.getRequest());
    }

    @Test
    void letsGatedPathsThroughWithTheRightKey() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = run("secret", "/test-nasa", "secret", response);

        assertNotNull(chain.getRequest());
    }

    @Test
    void leavesReadEndpointsOpen() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = run("secret", "/api/neo/dashboard", null, response);

        assertNotNull(chain.getRequest());
    }

    @Test
    void staysOpenWhenNoKeyIsConfigured() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = run("", "/test-nasa", null, response);

        assertNotNull(chain.getRequest());
    }
}
