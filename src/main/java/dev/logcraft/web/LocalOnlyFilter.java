package dev.logcraft.web;

import dev.logcraft.config.AccessToken;
import dev.logcraft.service.SecurityAudit;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
import java.util.regex.Pattern;

/**
 * 127.0.0.1 에만 열려 있어도, 같은 PC의 브라우저에서 연 다른 웹사이트가 이 서버로 요청을 보낼 수 있다.
 * <ul>
 *   <li>Host 검사: DNS 리바인딩(공격자 도메인을 127.0.0.1로 돌려 데이터를 읽는 것)을 막는다.</li>
 *   <li>Origin/Referer 검사: 다른 사이트가 몰래 폼을 제출하는 CSRF(설정 변경, 저장소 삭제 등)를 막는다.</li>
 * </ul>
 * 훅의 curl 처럼 Origin 이 없는 요청은 브라우저가 보낸 것이 아니므로 통과시킨다.
 * <ul>
 *   <li>접근 토큰: 127.0.0.1 은 같은 PC 의 다른 OS 사용자도 접속할 수 있다. 데이터 폴더의 토큰을 쿠키·헤더로 가진 요청만 받는다
 *       ({@link AccessToken}). 처음에는 프로그램이 연 {@code /?token=…} 주소로 쿠키를 받고, 토큰은 주소에서 지운다</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> LOCAL_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    /** 데이터가 없는 화면 파일(app-해시.css 등)은 토큰 없이도 준다: 토큰 안내 화면도 같은 모양으로 보이게 */
    private static final Pattern PUBLIC_ASSET = Pattern.compile("^/[A-Za-z0-9._-]+\\.(css|js|svg|png|ico)$");
    /** 쿠키는 포트를 가리지 않는다: 실제(18080)와 데모(18081)가 서로의 쿠키를 덮어쓰지 않게 이름에 포트를 붙인다 */
    private static final int COOKIE_DAYS = 400;

    private final int port;
    private final SecurityAudit audit;
    private final AccessToken token;

    @Autowired
    public LocalOnlyFilter(@Value("${server.port}") int port, SecurityAudit audit, AccessToken token) {
        this.port = port;
        this.audit = audit;
        this.token = token;
    }

    /** 테스트용: 기록 없이 */
    LocalOnlyFilter(int port, AccessToken token) {
        this(port, null, token);
    }

    String cookieName() {
        return "logcraft_token_" + port;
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
        if (!tokenAccepted(req, res)) return;
        chain.doFilter(req, res);
    }

    /** 접근 토큰 확인. 통과면 true, 아니면 응답(쿠키 저장 후 이동, 안내 화면)을 쓰고 false */
    private boolean tokenAccepted(HttpServletRequest req, HttpServletResponse res) throws IOException {
        if (token == null || PUBLIC_ASSET.matcher(req.getRequestURI()).matches()) return true;

        // GET 주소에서만 받는다 (POST 본문을 여기서 읽지 않게)
        String fromUrl = "GET".equalsIgnoreCase(req.getMethod()) ? req.getParameter(AccessToken.PARAM) : null;
        if (fromUrl != null) {
            // 이미 쿠키가 있으면 주소의 값이 틀려도(이미 쓴 일회용 주소를 다시 연 경우) 막지 않는다
            if (token.matches(fromUrl) || token.redeemTicket(fromUrl) || token.matches(cookie(req))) {
                // 쿠키로 저장하고 토큰을 뺀 주소로 다시 연다 (주소창·방문 기록·Referer 에 토큰이 남지 않게)
                res.addHeader("Set-Cookie", cookieName() + "=" + token.value() + "; Path=/; Max-Age=" + COOKIE_DAYS * 86400L
                        + "; HttpOnly; SameSite=Strict");
                res.setStatus(HttpServletResponse.SC_SEE_OTHER);
                res.setHeader("Location", withoutToken(req));
                return false;
            }
            record(SecurityAudit.Kind.TOKEN_REJECTED, req, "주소의 토큰이 맞지 않음");
            return deny(req, res);
        }
        String header = req.getHeader(AccessToken.HEADER);
        if (header != null) {
            if (token.matches(header)) return true;
            record(SecurityAudit.Kind.TOKEN_REJECTED, req, "헤더의 토큰이 맞지 않음");
            return deny(req, res);
        }
        String cookie = cookie(req);
        if (cookie != null) {
            if (token.matches(cookie)) return true;
            record(SecurityAudit.Kind.TOKEN_REJECTED, req, "쿠키의 토큰이 맞지 않음 (토큰을 바꾼 뒤 예전 쿠키일 수 있음)");
            return deny(req, res);
        }
        record(SecurityAudit.Kind.TOKEN_MISSING, req, "토큰 없음");
        return deny(req, res);
    }

    private String cookie(HttpServletRequest req) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) if (cookieName().equals(c.getName())) return c.getValue();
        return null;
    }

    /** 요청 주소에서 token 만 뺀다 (다른 값은 그대로) */
    static String withoutToken(HttpServletRequest req) {
        String q = req.getQueryString();
        StringBuilder rest = new StringBuilder();
        if (q != null) {
            for (String part : q.split("&")) {
                if (part.isEmpty() || part.equals(AccessToken.PARAM) || part.startsWith(AccessToken.PARAM + "=")) continue;
                rest.append(rest.isEmpty() ? "?" : "&").append(part);
            }
        }
        String path = req.getRequestURI();
        return (path == null || path.isEmpty() ? "/" : path) + rest;
    }

    /** 401: 화면 요청이면 여는 방법을, API·훅이면 짧은 문장을 */
    private boolean deny(HttpServletRequest req, HttpServletResponse res) throws IOException {
        res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        res.setHeader("Cache-Control", "no-store");
        if (req.getRequestURI().startsWith("/api/")) {
            res.setContentType("application/json;charset=UTF-8");
            res.getWriter().write("{\"error\":\"접근 토큰이 필요합니다 (" + AccessToken.HEADER + " 헤더)\"}");
            return false;
        }
        res.setContentType("text/html;charset=UTF-8");
        res.getWriter().write("""
                <!doctype html><html lang="ko"><head><meta charset="utf-8"><title>logCraft — 여는 방법</title>
                <meta name="viewport" content="width=device-width, initial-scale=1"><link rel="stylesheet" href="/app.css"></head>
                <body><main class="container"><div class="card">
                <h1>이 브라우저로는 아직 열 수 없습니다</h1>
                <p>logCraft 는 이 PC 의 다른 사용자가 기록을 보지 못하게, 처음 여는 브라우저에서 접근 토큰을 한 번 확인합니다.</p>
                <ol>
                  <li><b>Windows</b>: logCraft 실행 창을 닫고 다시 실행하면(<code>run.bat</code>) 토큰이 붙은 주소로 브라우저가 열립니다.</li>
                  <li><b>실행 창</b>에 나온 <code>?token=</code> 이 붙은 주소를 이 브라우저에서 여세요.</li>
                  <li>또는 데이터 폴더(기본은 사용자 폴더의 <code>.logcraft</code>)의 <code>access-token</code> 파일 내용을 아래에 붙여 넣으세요.</li>
                </ol>
                <form method="get" action="/"><input name="token" type="password" autocomplete="off" placeholder="access-token 내용" required>
                <button type="submit" class="primary">열기</button></form>
                <p class="muted small">한 번 열면 이 브라우저에 400일 동안 기억됩니다.</p>
                </div></main></body></html>
                """);
        return false;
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
