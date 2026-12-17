package dev.careerlog.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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

    public LocalOnlyFilter(@Value("${server.port}") int port) {
        this.port = port;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!isLocalHost(req.getHeader("Host"))) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "이 프로그램은 http://127.0.0.1:" + port + " 로만 열 수 있습니다");
            return;
        }
        if (!SAFE_METHODS.contains(req.getMethod().toUpperCase(Locale.ROOT)) && !sameOrigin(req)) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "다른 웹사이트에서 보낸 요청은 받지 않습니다");
            return;
        }
        chain.doFilter(req, res);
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

    /** Origin(없으면 Referer)이 이 서버 주소인지. 둘 다 없으면 브라우저 요청이 아니므로 허용 */
    boolean sameOrigin(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isBlank()) origin = req.getHeader("Referer");
        if (origin == null || origin.isBlank()) return true;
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
