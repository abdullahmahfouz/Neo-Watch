package com.abdullah.neowatch.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RateLimitFilterTest {

    @Test
    void capsPostIngestAtTenRequestsPerMinute() throws Exception {
        RateLimitFilter filter = new RateLimitFilter();

        for (int i = 0; i < 10; i++) {
            assertEquals(200, postIngest(filter));
        }

        assertEquals(429, postIngest(filter));
    }

    private int postIngest(RateLimitFilter filter) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", "/ingest"), response, new MockFilterChain());
        return response.getStatus();
    }
}
