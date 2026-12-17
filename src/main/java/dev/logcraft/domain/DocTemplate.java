package dev.logcraft.domain;

import java.time.OffsetDateTime;

/** 사용자가 정의한 문서 종류 */
public class DocTemplate {
    public Long id;
    public String name;
    /** 어떻게 써 달라는 지시 (구성, 길이, 말투 등) */
    public String instruction;
    /** 회사 밖 독자용이면 true: 고객사·내부 이름을 일반화한다 */
    public boolean isExternal;
    public OffsetDateTime createdAt;
}
