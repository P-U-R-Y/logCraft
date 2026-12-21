package dev.logcraft.support;

import java.lang.reflect.UndeclaredThrowableException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import dev.logcraft.llm.LlmException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

/**
 * 예외를 사용자에게 보여 줄 문장으로 바꾼다. 화면·API·백그라운드 작업이 모두 이 규칙을 따른다.
 * <ul>
 *   <li>입력이 잘못됐거나(IllegalArgument), 지금 할 수 없거나(IllegalState), 대상이 없거나(NotFound), LLM 문제는
 *       그 문장을 그대로 보여 준다 — 사용자가 고칠 수 있는 내용이다.</li>
 *   <li>그 밖의 예상하지 못한 오류는 내부 내용(클래스 이름, SQL, 경로)을 숨기고 오류 번호만 보여 주며,
 *       자세한 내용은 같은 번호로 로그에 남긴다.</li>
 * </ul>
 */
public final class UserMessages {

    private static final Logger log = LoggerFactory.getLogger(UserMessages.class);

    private UserMessages() {}

    public static String of(Throwable e) {
        Throwable t = unwrap(e);
        if (isExpected(t)) {
            String m = t.getMessage();
            return m == null || m.isBlank() ? "요청을 처리하지 못했습니다" : m;
        }
        String id = UUID.randomUUID().toString().substring(0, 8);
        log.error("예상하지 못한 오류 [{}]", id, t);
        return "처리하지 못했습니다 (오류 번호 " + id + "). 같은 문제가 계속되면 데이터 폴더의 logs/logcraft.log 에서 이 번호를 찾아 보세요 (설정 → 데이터 폴더)";
    }

    public static boolean isExpected(Throwable t) {
        return t instanceof IllegalArgumentException || t instanceof IllegalStateException
                || t instanceof NotFoundException || t instanceof LlmException;
    }

    private static Throwable unwrap(Throwable e) {
        Throwable t = e;
        while ((t instanceof CompletionException || t instanceof ExecutionException
                || t instanceof UndeclaredThrowableException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }
}
