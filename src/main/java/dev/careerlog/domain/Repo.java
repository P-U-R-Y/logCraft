package dev.careerlog.domain;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 등록한 저장소(프로젝트) */
public class Repo {
    public Long id;
    public String name;
    public String localPath;
    public String projectName;
    public String clientName;
    /** 내보낼 때 쓰는 일반화 이름 (예: shop-api, payment-gateway) */
    public String exportName;
    public String myRole;
    public LocalDate periodStart;
    public LocalDate periodEnd;
    /** 이 날짜 이후 커밋만 백필 (비우면 전체) */
    public LocalDate backfillFrom;
    public String lastScannedHash;
    public OffsetDateTime lastScannedAt;
    public boolean hookInstalled;
    public boolean active;
    public OffsetDateTime createdAt;

    // 화면용 집계 (조회 시에만 채워짐)
    public Integer commitCount;
    public Integer pendingCount;
}
