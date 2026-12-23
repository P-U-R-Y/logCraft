package dev.logcraft.web;

import dev.logcraft.support.UserMessages;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.net.URI;

/**
 * 화면 컨트롤러의 '처리하고 결과 알리기' 도우미.
 * 처리 결과 문구(또는 오류)를 다음 화면에 한 번 보여 주고(flash) redirect 한다.
 * (모든 화면 공통 데이터는 GlobalModelAdvice, 화면 오류는 PageExceptionHandler)
 */
public final class Flash {

    private Flash() {
    }

    public interface Action {
        String run() throws Exception;
    }

    /** 일을 하고, 결과 문구(또는 오류)를 다음 화면에 한 번 보여 준 뒤 redirect 한다. 문구가 null 이면 알리지 않는다 */
    public static String act(RedirectAttributes ra, String redirect, Action a) {
        try {
            String msg = a.run();
            if (msg != null) ra.addFlashAttribute("ok", msg);
        } catch (Exception e) {
            ra.addFlashAttribute("error", UserMessages.of(e));
        }
        return "redirect:" + keepView(redirect);
    }

    /**
     * 목록에서 버튼을 눌렀을 때 보던 조건(검색·필터·쪽)을 그대로 두고 돌아간다.
     * 같은 화면에서 온 요청일 때만 Referer 의 질의 부분을 붙인다 (이 서버가 아닌 주소로는 가지 않는다)
     */
    public static String keepView(String redirect) {
        if (redirect.contains("?") || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a)) return redirect;
        String referer = a.getRequest().getHeader("Referer");
        if (referer == null) return redirect;
        try {
            URI u = URI.create(referer);
            int hash = redirect.indexOf('#');
            String path = hash < 0 ? redirect : redirect.substring(0, hash), anchor = hash < 0 ? "" : redirect.substring(hash);
            return u.getRawQuery() != null && path.equals(u.getRawPath()) ? path + "?" + u.getRawQuery() + anchor : redirect;
        } catch (IllegalArgumentException e) {
            return redirect;
        }
    }

    /** 다른 사이트로 가는 redirect 를 막는다: 이 서버 안 경로(/...)만, 아니면 fallback */
    public static String localPath(String back, String fallback) {
        return back != null && back.startsWith("/") && !back.startsWith("//") ? back : fallback;
    }

    public static String nz(String s) {
        return s == null ? "" : s;
    }

    public static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
