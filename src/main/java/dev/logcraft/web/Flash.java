package dev.logcraft.web;

import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.*;
import dev.logcraft.llm.ClaudeCliEngine;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.*;
import dev.logcraft.service.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.*;

import org.springframework.web.bind.annotation.ControllerAdvice;

/** 화면 컨트롤러가 함께 쓰는 것: 처리 결과 알림(flash)과 모든 화면 위쪽의 LLM 연결 오류 */
@ControllerAdvice(annotations = Controller.class)
public class Flash {

    private final AnalysisService analysis;
    private final boolean demo;
    private final dev.logcraft.config.RuntimeConfig cfg;

    public Flash(AnalysisService analysis, dev.logcraft.config.RuntimeConfig cfg,
                 @org.springframework.beans.factory.annotation.Value("${app.demo:false}") boolean demo) {
        this.analysis = analysis;
        this.cfg = cfg;
        this.demo = demo;
    }

    /** 데모 모드면 모든 화면 위쪽에 알린다 */
    @ModelAttribute("demoMode")
    public boolean demoMode() {
        return demo;
    }

    /** 모든 화면의 <html data-theme> (system / light / dark) */
    @ModelAttribute("theme")
    public String theme() {
        return cfg.theme();
    }

    /** 모든 화면 상단에 LLM 연결 문제를 띄운다 */
    @ModelAttribute("engineError")
    public String engineError() {
        return analysis.lastEngineError();
    }

    public interface Action {
        String run() throws Exception;
    }

    /** 일을 하고, 결과 문구(또는 오류)를 다음 화면에 한 번 보여 준 뒤 redirect 한다 */
    public static String act(RedirectAttributes ra, String redirect, Action a) {
        try {
            String msg = a.run();
            if (msg != null) ra.addFlashAttribute("ok", msg);
        } catch (Exception e) {
            ra.addFlashAttribute("error", dev.logcraft.support.UserMessages.of(e));
        }
        return "redirect:" + redirect;
    }

    // ------------------------------------------------------------------ 화면 오류 (모든 화면 컨트롤러 공통)
    /** 없는 작업·문서 등을 열었을 때 */
    @org.springframework.web.bind.annotation.ExceptionHandler(dev.logcraft.support.NotFoundException.class)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NOT_FOUND)
    public String notFound(dev.logcraft.support.NotFoundException e, org.springframework.ui.Model m) {
        return errorPage(m, 404, "찾을 수 없습니다", e.getMessage());
    }

    /** 주소의 숫자·날짜가 잘못됐거나 필요한 값이 빠졌을 때 */
    @org.springframework.web.bind.annotation.ExceptionHandler({
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.validation.BindException.class})
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    public String badRequest(Exception e, org.springframework.ui.Model m) {
        return errorPage(m, 400, "입력값을 확인해 주세요", "주소나 입력값의 형식이 올바르지 않습니다 (숫자·날짜 형식 등). 이전 화면으로 돌아가 다시 시도해 주세요");
    }

    /**
     * 그 밖의 예상하지 못한 오류. Spring 기본 500 화면(스택 정보) 대신 오류 번호가 있는 안내 화면을 보여 준다.
     * 상태 코드를 스스로 가진 예외(ResponseStatusException 등)는 Spring 이 처리하도록 그대로 넘긴다.
     */
    @org.springframework.web.bind.annotation.ExceptionHandler(Exception.class)
    public String unexpected(Exception e, org.springframework.ui.Model m, jakarta.servlet.http.HttpServletResponse res) throws Exception {
        if (e instanceof org.springframework.web.ErrorResponse
                || org.springframework.core.annotation.AnnotatedElementUtils.hasAnnotation(e.getClass(), org.springframework.web.bind.annotation.ResponseStatus.class)) {
            throw e;
        }
        boolean expected = dev.logcraft.support.UserMessages.isExpected(e);
        res.setStatus(expected ? 400 : 500);
        return errorPage(m, expected ? 400 : 500,
                expected ? "처리할 수 없는 요청입니다" : "화면을 열지 못했습니다",
                dev.logcraft.support.UserMessages.of(e));
    }

    private String errorPage(org.springframework.ui.Model m, int status, String title, String message) {
        m.addAttribute("status", status);
        m.addAttribute("title", title);
        m.addAttribute("message", message);
        m.addAttribute("page", "");
        return "error";
    }

    /** 다른 사이트로 가는 redirect 를 막는다 */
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
