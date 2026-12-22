package dev.logcraft.llm;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.mapper.SecurityEventMapper;
import dev.logcraft.mapper.UsageMapper;
import dev.logcraft.service.Prompts;
import dev.logcraft.service.SecurityAudit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** 어떤 기능이 무엇을 넣든 비밀값은 엔진에 닿지 않는다 */
class LlmRouterRedactionTest {

    static class Recording implements LlmEngine {
        String seen = "";

        @Override
        public String name() {
            return "rec";
        }

        @Override
        public String complete(LlmTask task, String system, String user) {
            seen = system + "\n" + user;
            return "ok";
        }

        @Override
        public String modelLabel(LlmTask task) {
            return "rec";
        }
    }

    final Recording engine = new Recording();
    final SecurityAudit audit = new SecurityAudit(mock(SecurityEventMapper.class));
    final LlmRouter router = new LlmRouter(List.of(engine),
            new RuntimeConfig(new AppProperties(null, null, null, new AppProperties.Llm("rec", "rec", null, null, null, null), null, null),
                    mock(UsageMapper.class), false),
            mock(UsageMapper.class), audit);

    @ParameterizedTest
    @EnumSource(LlmTask.class)
    void 모든_종류의_호출에서_가린다(LlmTask task) {
        router.complete(task, "지시: 접속은 password=Hunter2Secret99", "메시지: 키 ghp_abcdefghijklmnopqrstuvwxyz0123456789\n답: 비밀번호: Abc12345!");
        assertThat(engine.seen).doesNotContain("Hunter2Secret99").doesNotContain("ghp_").doesNotContain("Abc12345!").contains(SecretRedactor.MASK);
        assertThat(audit.sinceStart(SecurityAudit.Kind.SECRET_REDACTED)).isEqualTo(3);
    }

    @Test
    void 비밀값이_없으면_그대로_넘기고_기록하지_않는다() {
        router.complete(LlmTask.ASSISTANT, "지시", "토큰 만료를 30분으로 바꾼 작업을 정리해줘");
        assertThat(engine.seen).contains("토큰 만료를 30분으로 바꾼 작업을 정리해줘");
        assertThat(audit.sinceStart(SecurityAudit.Kind.SECRET_REDACTED)).isZero();
    }

    @Test
    void 기본_프롬프트는_바뀌지_않는다() {
        for (Prompts.Prompt p : Prompts.ALL) assertThat(SecretRedactor.redact(p.text())).as(p.name()).isEqualTo(p.text());
    }
}
