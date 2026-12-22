package dev.logcraft.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 로컬 접근 토큰. 서버는 127.0.0.1 에만 열리지만, 이 주소는 같은 PC 의 다른 OS 사용자도 접속할 수 있다
 * (원격 데스크톱 서버, 여러 계정이 로그인한 PC). 데이터 폴더를 본인만 열 수 있게 해도 웹 화면으로는 우회되므로,
 * 데이터 폴더 안에 둔 토큰을 아는 요청만 받는다 (Jupyter 와 같은 방식).
 * <ul>
 *   <li>파일: {@code <데이터 폴더>/access-token}. 데이터 폴더 권한을 따르고, macOS·Linux 에서는 600 으로</li>
 *   <li>브라우저: 프로그램이 화면을 열 때 {@code /?token=…} 으로 넘기면 쿠키로 저장된다 ({@code LocalOnlyFilter})</li>
 *   <li>커밋 훅: 커밋할 때마다 이 파일을 읽어 {@code X-Logcraft-Token} 헤더로 보낸다</li>
 *   <li>바꾸려면: 프로그램을 끄고 파일을 지운 뒤 다시 켠다 (브라우저는 다시 열린 주소로 새 쿠키를 받는다)</li>
 * </ul>
 */
public final class AccessToken {

    public static final String FILE = "access-token";
    public static final String HEADER = "X-Logcraft-Token";
    public static final String PARAM = "token";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path file;
    private final byte[] value;

    private AccessToken(Path file, byte[] value) {
        this.file = file;
        this.value = value;
    }

    /** 데이터 폴더의 토큰을 읽고, 없거나 비어 있으면 새로 만든다 */
    public static AccessToken load(Path home) {
        Path f = home.resolve(FILE);
        try {
            Files.createDirectories(home);
            String v = Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8).strip() : "";
            if (v.length() < 32) {
                v = random();
                Files.writeString(f, v + "\n", StandardCharsets.UTF_8);
            }
            restrict(f);
            return new AccessToken(f, v.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("접근 토큰을 만들지 못했습니다 (" + f + "): " + e.getMessage(), e);
        }
    }

    private static void restrict(Path f) {
        try {
            if (Files.getFileStore(f).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows: 데이터 폴더 권한(본인·SYSTEM·관리자)을 물려받는다
        }
    }

    /** 걸리는 시간으로 값을 알아낼 수 없게 길이와 상관없이 같은 방식으로 비교 */
    public boolean matches(String candidate) {
        if (candidate == null || candidate.isEmpty()) return false;
        return MessageDigest.isEqual(value, candidate.strip().getBytes(StandardCharsets.UTF_8));
    }

    /** 프로그램이 브라우저를 열 때만 쓰는 일회용 값과 만료 시각 */
    private record Ticket(byte[] value, long expiresAt) {}

    private static final long TICKET_MILLIS = 10 * 60_000L;
    private final AtomicReference<Ticket> ticket = new AtomicReference<>();

    /**
     * 브라우저를 여는 주소에 토큰 대신 넣는 일회용 값 (한 번, 10분). 브라우저를 여는 명령줄은 작업 관리자·보안 프로그램
     * 기록에 남을 수 있어, 계속 쓸 수 있는 토큰은 넣지 않는다.
     */
    public String issueTicket() {
        String v = random();
        ticket.set(new Ticket(v.getBytes(StandardCharsets.UTF_8), System.currentTimeMillis() + TICKET_MILLIS));
        return v;
    }

    /** 일회용 값이 맞으면 써 버리고 true */
    public boolean redeemTicket(String candidate) {
        Ticket t = ticket.get();
        if (t == null || candidate == null || !MessageDigest.isEqual(t.value(), candidate.strip().getBytes(StandardCharsets.UTF_8))) return false;
        return ticket.compareAndSet(t, null) && System.currentTimeMillis() < t.expiresAt();
    }

    private static String random() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public String value() {
        return new String(value, StandardCharsets.UTF_8);
    }

    public Path file() {
        return file;
    }
}
