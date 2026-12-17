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

    public Flash(AnalysisService analysis, @org.springframework.beans.factory.annotation.Value("${app.demo:false}") boolean demo) {
        this.analysis = analysis;
        this.demo = demo;
    }

    /** 데모 모드면 모든 화면 위쪽에 알린다 */
    @ModelAttribute("demoMode")
    public boolean demoMode() {
        return demo;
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
            ra.addFlashAttribute("error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
        return "redirect:" + redirect;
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
