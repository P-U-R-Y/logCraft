package dev.careerlog.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class LocalOnlyFilterTest {

    private final LocalOnlyFilter filter = new LocalOnlyFilter(18080);

    private int status(String method, String host, String origin) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, "/settings/runtime");
        if (host != null) req.addHeader("Host", host);
        if (origin != null) req.addHeader("Origin", origin);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res.getStatus();
    }

    @Test
    void allowsOwnPages() throws Exception {
        assertEquals(200, status("GET", "127.0.0.1:18080", null));
        assertEquals(200, status("POST", "127.0.0.1:18080", "http://127.0.0.1:18080"));
        assertEquals(200, status("POST", "localhost:18080", "http://localhost:18080"));
    }

    @Test
    void allowsHookWithoutOrigin() throws Exception {
        assertEquals(200, status("POST", "127.0.0.1:18080", null)); // curl 훅
    }

    @Test
    void blocksOtherWebsites() throws Exception {
        assertEquals(403, status("POST", "127.0.0.1:18080", "https://evil.example"));
        assertEquals(403, status("POST", "127.0.0.1:18080", "http://127.0.0.1:9999"));
        assertEquals(403, status("POST", "127.0.0.1:18080", "null"));
    }

    @Test
    void blocksDnsRebinding() throws Exception {
        assertEquals(403, status("GET", "evil.example:18080", null));
        assertEquals(403, status("GET", "127.0.0.1:9999", null));
        assertEquals(403, status("GET", null, null));
    }
}
