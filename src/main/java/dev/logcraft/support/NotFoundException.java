package dev.logcraft.support;

/** 화면이나 API 가 가리킨 대상(작업, 문서, 저장소 등)이 없을 때 */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }

    /** null 이면 '○○ 을(를) 찾을 수 없습니다' */
    public static <T> T require(T value, String what) {
        if (value == null) throw new NotFoundException(what + " 을(를) 찾을 수 없습니다. 지워졌거나 주소가 잘못되었을 수 있어요");
        return value;
    }
}
