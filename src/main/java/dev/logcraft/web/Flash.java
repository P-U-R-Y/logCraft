package dev.logcraft.web;

import dev.logcraft.support.UserMessages;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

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
        return "redirect:" + redirect;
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
