package dev.logcraft.service;

import dev.logcraft.config.AppHome;
import dev.logcraft.config.DataFolderGuard.Access;
import dev.logcraft.config.DataFolderGuard.Report;
import org.springframework.stereotype.Service;

/**
 * 데이터 폴더 확인 결과를 화면에 맞는 말로 바꾼다. 확인 자체는 DB 를 열기 전에 {@link AppHome#init()} 이 한다.
 */
@Service
public class DataFolderService {

    public Report report() {
        return AppHome.report();
    }

    /** 모든 화면 위쪽에 띄울 경고. 문제가 없으면 null */
    public String warning() {
        Report r = report();
        if (r.sync() != null) {
            return "데이터 폴더가 " + r.sync() + " 동기화 폴더 안에 있습니다 (" + r.home() + "). "
                    + "원본 커밋 기록·분석 결과·백업이 클라우드로 올라갈 수 있어요. 프로그램을 끄고 폴더를 동기화되지 않는 곳으로 옮긴 뒤 "
                    + "run.bat --logcraft.home=옮긴폴더 로 실행하세요.";
        }
        if (r.access() == Access.OPEN) {
            return "데이터 폴더를 이 PC 의 다른 사용자도 열 수 있습니다 (" + String.join(", ", r.others()) + "). "
                    + "설정 → 데이터 폴더에서 확인하세요.";
        }
        return null;
    }

    /** 설정 화면의 한 줄 상태 */
    public String accessText() {
        Report r = report();
        return switch (r.access()) {
            case PRIVATE -> "본인만 열 수 있음";
            case TIGHTENED -> "이번 실행에서 본인만 열 수 있게 좁힘 (전에 열려 있던 대상: " + r.detail() + ")";
            case OPEN -> "다른 사용자도 열 수 있음: " + String.join(", ", r.others())
                    + (protectionOff() ? " — 권한을 바꾸지 않게 설정되어 있습니다 (logcraft.protect-data=false)" : " — 좁히지 못했습니다");
            case UNKNOWN -> "확인하지 못함 (" + r.detail() + ")";
        };
    }

    /** 접근 표시: good(본인만) / bad(다른 사용자도) / unknown */
    public String accessState() {
        return switch (report().access()) {
            case PRIVATE, TIGHTENED -> "good";
            case OPEN -> "bad";
            case UNKNOWN -> "unknown";
        };
    }

    private static boolean protectionOff() {
        return "false".equalsIgnoreCase(System.getProperty("logcraft.protect-data", "true"));
    }

    /** 접근 토큰 파일 (다른 브라우저에서 처음 열 때 이 내용을 붙여 넣는다) */
    public String tokenFile() {
        return AppHome.accessToken().file().toString();
    }

    /** 로그 파일 (오류 번호로 원인을 찾는 곳) */
    public String logFile() {
        return report().home().resolve("logs").resolve("logcraft.log").toString();
    }

    /** 원본 DB 가 있는 폴더 (복원 안내용) */
    public String dbDir() {
        return report().home().resolve("db").toString();
    }
}
