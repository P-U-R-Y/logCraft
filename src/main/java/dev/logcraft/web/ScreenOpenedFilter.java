package dev.logcraft.web;

import dev.logcraft.service.EffectRecorder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 화면(HTML)을 제대로 연 날을 남긴다. 주소·내용은 보지 않는다. 접근 토큰 검사(LocalOnlyFilter)를 지난 요청만 여기까지 온다 */
@Component
public class ScreenOpenedFilter extends OncePerRequestFilter {

    private final EffectRecorder effect;

    public ScreenOpenedFilter(EffectRecorder effect) {
        this.effect = effect;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        chain.doFilter(req, res);
        String type = res.getContentType();
        if ("GET".equals(req.getMethod()) && res.getStatus() == 200 && type != null && type.startsWith("text/html")) effect.screenOpened();
    }
}
