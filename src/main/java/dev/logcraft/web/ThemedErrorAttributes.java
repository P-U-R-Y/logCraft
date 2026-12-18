package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.WebRequest;

import java.util.Map;

/**
 * 컨트롤러를 거치지 않는 오류 화면(없는 주소 등)도 고른 테마로 보이게 한다.
 * 화면 컨트롤러의 오류는 Flash 가 처리하고, 이것은 Spring 의 기본 오류 처리(/error)에만 쓰인다.
 */
@Component
public class ThemedErrorAttributes extends DefaultErrorAttributes {

    private final RuntimeConfig cfg;

    public ThemedErrorAttributes(RuntimeConfig cfg) {
        this.cfg = cfg;
    }

    @Override
    public Map<String, Object> getErrorAttributes(WebRequest request, ErrorAttributeOptions options) {
        Map<String, Object> attrs = super.getErrorAttributes(request, options);
        try {
            attrs.put("theme", cfg.theme());
        } catch (RuntimeException e) {
            attrs.put("theme", "system"); // 설정을 읽지 못해도 오류 화면은 보여야 한다
        }
        return attrs;
    }
}
