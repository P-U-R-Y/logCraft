package dev.logcraft.web;

import dev.logcraft.support.NotFoundException;
import dev.logcraft.support.UserMessages;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * JSON API 컨트롤러의 공통 오류 응답: {"error": "..."}.
 * 화면용 오류 처리(PageExceptionHandler)보다 먼저 적용되도록 각 API 컨트롤러가 이 클래스를 상속한다
 * (컨트롤러 안의 @ExceptionHandler 가 ControllerAdvice 보다 우선).
 */
abstract class ApiSupport {

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<Map<String, String>> notFound(Exception e) {
        return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
    }

    /** 요청 형식 오류는 400 과 일반 문구, 예상한 오류는 그 문구, 나머지는 500 과 오류 번호 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> error(Exception e) {
        boolean malformed = e instanceof MissingServletRequestParameterException
                || e instanceof HttpMessageNotReadableException || e instanceof DateTimeParseException;
        int status = UserMessages.isExpected(e) || malformed ? 400 : 500;
        String msg = status == 400 && !UserMessages.isExpected(e) ? "요청 형식이 올바르지 않습니다" : UserMessages.of(e);
        return ResponseEntity.status(status).body(Map.of("error", msg));
    }
}
