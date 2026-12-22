package dev.logcraft.llm;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 인터넷·VPN 이 끊겼거나 서비스가 잠깐 응답하지 않음. 기다리면 풀리므로 커밋을 실패로 치지 않고,
 * 고칠 설정도 없으므로 '설정을 확인하세요'라고 하지 않는다. 간격을 늘려 가며 알아서 다시 시도한다.
 */
public class LlmNetworkException extends LlmUnavailableException {

    private static final Pattern NETWORK = Pattern.compile(
            "enotfound|econnrefused|econnreset|etimedout|eai_again|enetunreach|ehostunreach|getaddrinfo|socket hang up|fetch failed"
                    + "|connection error|network error|connection (was )?(reset|refused|closed)|unable to connect|could not connect"
                    + "|error sending request|stream disconnected|연결하지 못했습니다"
                    + "|overloaded|internal server error|bad gateway|service unavailable|gateway timeout|api(?: error:?)? 5\\d\\d\\b");

    public LlmNetworkException(String message, Throwable cause) {
        super(message, cause);
    }

    /** 기다리면 풀릴 문제로 보이는 오류 문구인지 */
    public static boolean looksLike(String message) {
        return message != null && NETWORK.matcher(message.toLowerCase(Locale.ROOT)).find();
    }
}
