package dev.logcraft.domain;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 보안 기록 한 줄: 하루·종류마다 건수와 마지막 한 건 */
public class SecurityEvent {
    public LocalDate eventDay;
    public String kind;
    public long eventCount;
    public OffsetDateTime lastAt;
    public String lastDetail;
}
