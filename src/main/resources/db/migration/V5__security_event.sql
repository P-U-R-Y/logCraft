-- 보안 기록: 하루·종류마다 한 줄로 모은다 (요청이 쏟아져도 표가 커지지 않게). 180일이 지나면 지운다
CREATE TABLE security_event (
    event_day   DATE        NOT NULL,   -- DAY 는 H2 예약어
    kind        VARCHAR(40) NOT NULL,   -- HOST_REJECTED / CROSS_SITE_REJECTED / SECRET_REDACTED / EXPORT_STOPPED / ...
    event_count BIGINT      DEFAULT 0 NOT NULL,
    last_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    last_detail VARCHAR(300),            -- 마지막 한 건의 요약 (값은 정리하고 줄임: 비밀값·원문은 넣지 않는다)
    PRIMARY KEY (event_day, kind)
);
