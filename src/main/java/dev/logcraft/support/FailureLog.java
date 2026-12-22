package dev.logcraft.support;

import org.slf4j.Logger;

/**
 * 잡아서 넘어가는 오류를 로그에 남기는 방법. 예상한 문제(입력·설정·LLM)는 한 줄이면 충분하지만,
 * 예상하지 못한 오류는 어디서 났는지(스택)까지 남겨야 고칠 수 있다.
 */
public final class FailureLog {

    private FailureLog() {}

    public static void warn(Logger log, String what, Exception e) {
        if (UserMessages.isExpected(e)) log.warn("{}: {}", what, e.getMessage());
        else log.warn(what, e);
    }
}
