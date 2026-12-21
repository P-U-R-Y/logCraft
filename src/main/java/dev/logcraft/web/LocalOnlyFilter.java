package dev.logcraft.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import dev.logcraft.service.SecurityAudit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * 127.0.0.1 에만 열려 있어도, 같은 PC의 브라우저에서 연 다른 웹사이트가 이 서버로 요청을 보낼 수 있다.
 * <ul>
 *   <li>Host 검사: DNS 리바인딩(공격자 도메인을 127.0.0.1로 돌려 데이터를 읽는 것)을 막는다.</li>
 *   <li>Origin/Referer 검사: 다른 사이트가 몰래 폼을 제출하는 CSRF(설정 변경, 저장소 삭제 등)를 막는다.</li>
 * </ul>
 * 훅의 curl 처럼 Origin 이 없는 요청은 브라우저가 보낸 것이 아니므로 통과시킨다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> LOCAL_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final int port;
    private final SecurityAudit audit;

    @Autowired
    public LocalOnlyFilter(@Value("${server.port}") int port, SecurityAudit audit) {
        this.port = port;
        this.audit = audit;
    }

    /** 테스트용: 기록 없이 */
    LocalOnlyFilter(int port) {
        this(port, null);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!isLocalHost(req.getHeader("Host"))) {
            record(SecurityAudit.Kind.HOST_REJECTED, req, "Host=" + req.getHeader("Host"));
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "이 프로그램은 http://127.0.0.1:" + port + " 로만 열 수 있습니다");
            return;
        }
        if (!SAFE_METHODS.contains(req.getMethod().toUpperCase(Locale.ROOT)) && !sameOrigin(req)) {
            String from = req.getHeader("Origin") != null ? "Origin=" + req.getHeader("Origin")
                    : req.getHeader("Referer") != null ? "Referer=" + req.getHeader("Referer")
                    : "Sec-Fetch-Site=" + req.getHeader("Sec-Fetch-Site");
            record(SecurityAudit.Kind.CROSS_SITE_REJECTED, req, from);
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "다른 웹사이트에서 보낸 요청은 받지 않습니다");
            return;
        }
        securityHeaders(res);
        chain.doFilter(req, res);
    }

    /**
     * 브라우저 보안 헤더. 화면은 이 서버의 파일만 쓰므로 다른 출처의 스크립트·프레임·폼 전송을 모두 막는다.
     * (LLM 이 만든 문서도 화면에 보이므로, 혹시 스크립트가 섞여도 실행되지 않게 하는 마지막 방어선)
     */
    static void securityHeaders(HttpServletResponse res) {
        res.setHeader("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                + "img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("X-Content-Type-Options", "nosniff");
        // no-referrer 로 두면 브라우저가 폼 POST 의 Origin 을 "null" 로 보내 아래 CSRF 검사에 막힌다.
        // same-origin: 같은 주소로는 출처를 보내고, 바깥 사이트로는 아무것도 보내지 않는다
        res.setHeader("Referrer-Policy", "same-origin");
        res.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        res.setHeader("Cross-Origin-Opener-Policy", "same-origin");
    }

    boolean isLocalHost(String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) return false;
        String h = hostHeader.trim().toLowerCase(Locale.ROOT);
        int colon = h.lastIndexOf(':');
        String name = h;
        String p = null;
        if (colon > 0 && !h.endsWith("]")) {
            name = h.substring(0, colon);
            p = h.substring(colon + 1);
        }
        return LOCAL_HOSTS.contains(name) && (p == null || p.equals(String.valueOf(port)));
    }

    /** 무엇을 막았는지: 방법·경로(쿼리 제외)와 출처. 값은 SecurityAudit 이 정리한다 */
    private void record(SecurityAudit.Kind kind, HttpServletRequest req, String from) {
        if (audit != null) audit.record(kind, req.getMethod() + " " + req.getRequestURI() + " (" + from + ")");
    }

    /**
     * Origin(없으면 Referer)이 이 서버 주소인지. 둘 다 없으면 보통 브라우저 요청이 아니므로(훅의 curl 등) 허용한다.
     * 다만 개인정보 보호 확장 등이 Origin·Referer 를 지운 브라우저 요청은, 브라우저가 붙이는 Sec-Fetch-Site 로 가린다:
     * 같은 출처(same-origin)나 사용자가 직접 연 것(none)이 아니면 막는다.
     */
    boolean sameOrigin(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isBlank()) origin = req.getHeader("Referer");
        if (origin == null || origin.isBlank()) {
            String site = req.getHeader("Sec-Fetch-Site");
            return site == null || site.isBlank() || site.equalsIgnoreCase("same-origin") || site.equalsIgnoreCase("none");
        }
        if ("null".equals(origin)) return false; // 샌드박스 iframe, 파일에서 연 페이지 등
        try {
            URI u = URI.create(origin.trim());
            if (!"http".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) return false;
            String host = u.getHost().toLowerCase(Locale.ROOT);
            if (host.equals("::1")) host = "[::1]";
            return LOCAL_HOSTS.contains(host) && u.getPort() == port;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
