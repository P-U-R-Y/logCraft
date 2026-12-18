package dev.logcraft.domain;

/**
 * DB·화면·JSON 에 문자열로 오가는 상태 값의 이름. 오타를 컴파일러가 잡도록 코드에서는 이 상수를 쓴다.
 *
 * <p>enum 대신 문자열 상수인 이유: 값이 MyBatis 열, Thymeleaf 비교(${w.status == 'CONFIRMED'}),
 * JSON API·화면 스크립트에 그대로 오간다. enum 으로 바꾸면 타입 변환기와 템플릿 비교를 모두 바꿔야 하고
 * (SpEL 에서 enum 과 문자열은 같지 않다) 얻는 것에 비해 깨질 곳이 많다.
 */
public final class Status {

    private Status() {
    }

    /** 커밋 분석 상태 (commit_log.summary_status) */
    public static final class Commit {
        public static final String PENDING = "PENDING";
        public static final String DONE = "DONE";
        public static final String FAILED = "FAILED";
        /** 분석할 파일이 없거나 사용자가 건너뛰게 한 커밋 */
        public static final String SKIPPED = "SKIPPED";

        private Commit() {
        }
    }

    /** 작업 상태 (work_item.status) */
    public static final class Work {
        public static final String DRAFT = "DRAFT";
        public static final String CONFIRMED = "CONFIRMED";

        private Work() {
        }
    }

    /** 내보내기 결과 (export_log.status) */
    public static final class Export {
        public static final String PUSHED = "PUSHED";
        public static final String COMMITTED = "COMMITTED";
        public static final String NO_CHANGE = "NO_CHANGE";
        public static final String FAILED = "FAILED";

        private Export() {
        }
    }

    /** 백그라운드 작업 상태 (화면의 진행 표시가 읽는다) */
    public static final class Job {
        public static final String QUEUED = "QUEUED";
        public static final String RUNNING = "RUNNING";
        public static final String DONE = "DONE";
        public static final String FAILED = "FAILED";

        private Job() {
        }
    }
}
