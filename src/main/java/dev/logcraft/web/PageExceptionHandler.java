package dev.logcraft.web;

import dev.logcraft.support.NotFoundException;
import dev.logcraft.support.UserMessages;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 화면 컨트롤러의 오류를 안내 화면(error.html)으로. JSON API 는 ApiSupport 가 먼저 처리한다.
 */
@ControllerAdvice(annotations = Controller.class)
public class PageExceptionHandler {

    /** 없는 작업·문서 등을 열었을 때 */
    @ExceptionHandler(NotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NotFoundException e, Model m) {
        return errorPage(m, 404, "찾을 수 없습니다", e.getMessage());
    }

    /** 주소의 숫자·날짜가 잘못됐거나 필요한 값이 빠졌을 때 */
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class, BindException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String badRequest(Exception e, Model m) {
        return errorPage(m, 400, "입력값을 확인해 주세요", "주소나 입력값의 형식이 올바르지 않습니다 (숫자·날짜 형식 등). 이전 화면으로 돌아가 다시 시도해 주세요");
    }

    /**
     * 그 밖의 예상하지 못한 오류. Spring 기본 500 화면(스택 정보) 대신 오류 번호가 있는 안내 화면을 보여 준다.
     * 상태 코드를 스스로 가진 예외(ResponseStatusException 등)는 Spring 이 처리하도록 그대로 넘긴다.
     */
    @ExceptionHandler(Exception.class)
    public String unexpected(Exception e, Model m, HttpServletResponse res) throws Exception {
        if (e instanceof ErrorResponse || AnnotatedElementUtils.hasAnnotation(e.getClass(), ResponseStatus.class)) {
            throw e;
        }
        boolean expected = UserMessages.isExpected(e);
        res.setStatus(expected ? 400 : 500);
        return errorPage(m, expected ? 400 : 500,
                expected ? "처리할 수 없는 요청입니다" : "화면을 열지 못했습니다",
                UserMessages.of(e));
    }

    private String errorPage(Model m, int status, String title, String message) {
        m.addAttribute("status", status);
        m.addAttribute("title", title);
        m.addAttribute("message", message);
        m.addAttribute("page", "");
        return "error";
    }
}
