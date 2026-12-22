package dev.logcraft.web;

import dev.logcraft.config.AccessToken;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class LocalOnlyFilterTest {

    @TempDir
    static Path home;
    static AccessToken token;
    private LocalOnlyFilter filter;

    @BeforeAll
    static void token() {
        token = AccessToken.load(home);
    }

    @BeforeEach
    void setUp() {
        filter = new LocalOnlyFilter(18080, token);
    }

    private int status(String method, String host, String origin) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, "/settings/runtime");
        if (host != null) req.addHeader("Host", host);
        if (origin != null) req.addHeader("Origin", origin);
        req.addHeader(AccessToken.HEADER, token.value());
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

    private int statusWithFetchSite(String site) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/settings/runtime");
        req.addHeader("Host", "127.0.0.1:18080");
        req.addHeader("Sec-Fetch-Site", site);   // Origin·Referer 는 지워진 브라우저 요청
        req.addHeader(AccessToken.HEADER, token.value());
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res.getStatus();
    }

    @Test
    void originStrippedBrowserRequestsAreJudgedBySecFetchSite() throws Exception {
        assertEquals(403, statusWithFetchSite("cross-site"));
        assertEquals(403, statusWithFetchSite("same-site"));   // 같은 PC 의 다른 포트·다른 이름
        assertEquals(200, statusWithFetchSite("same-origin"));
        assertEquals(200, statusWithFetchSite("none"));        // 주소창에 직접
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

    @Test
    void sendsSecurityHeaders() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/");
        req.addHeader("Host", "127.0.0.1:18080");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertTrue(res.getHeader("Content-Security-Policy").contains("script-src 'self'"));
        assertEquals("DENY", res.getHeader("X-Frame-Options"));
        // no-referrer 면 브라우저 폼 POST 의 Origin 이 "null" 이 되어 모든 저장이 막힌다
        assertEquals("same-origin", res.getHeader("Referrer-Policy"));
        assertEquals("nosniff", res.getHeader("X-Content-Type-Options"));
    }

    @Test
    void removesOnlyTheTokenFromTheAddress() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/work-items");
        req.setQueryString("token=abc&status=DRAFT&tokenX=1");
        assertEquals("/work-items?status=DRAFT&tokenX=1", LocalOnlyFilter.withoutToken(req));
        req.setQueryString("token=abc");
        assertEquals("/work-items", LocalOnlyFilter.withoutToken(req));
    }
}
