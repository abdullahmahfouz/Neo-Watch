package com.abdullah.neowatch.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.stream.Stream;

// Path rules shared by the security filters. Parses and matches with the same classes Spring MVC
// uses to pick a controller, so a filter and the routing can't disagree about which endpoint a
// request is for. Don't compare getRequestURI() as a string: it is the raw, undecoded request line.
final class RequestPaths {

    private static final PathPattern INGEST = pattern("/ingest");
    private static final PathPattern TEST_NASA = pattern("/test-nasa");
    private static final PathPattern API = pattern("/api/**");

    private RequestPaths() {
    }

    // The endpoints that call the live NASA API
    static boolean callsNasa(HttpServletRequest request) {
        return matchesAny(request, INGEST, TEST_NASA);
    }

    static boolean isApi(HttpServletRequest request) {
        return matchesAny(request, API);
    }

    private static boolean matchesAny(HttpServletRequest request, PathPattern... patterns) {
        PathContainer path = ServletRequestPathUtils.parse(request).pathWithinApplication();
        return Stream.of(patterns).anyMatch(pattern -> pattern.matches(path));
    }

    private static PathPattern pattern(String pattern) {
        return PathPatternParser.defaultInstance.parse(pattern);
    }
}
