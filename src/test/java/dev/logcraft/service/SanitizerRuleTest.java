package dev.logcraft.service;

import dev.logcraft.domain.MaskRule;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 정제 규칙이 실패하면 건너뛰지 않고 멈춘다: 건너뛰면 지우려던 말이 내보내기 저장소에 그대로 올라간다 */
class SanitizerRuleTest {

    static MaskRule rule(String pattern, String replacement, boolean regex) {
        MaskRule r = new MaskRule();
        r.id = 1L;
        r.pattern = pattern;
        r.replacement = replacement;
        r.isRegex = regex;
        return r;
    }

    static Sanitizer with(MaskRule... rules) {
        RepoMapper repos = mock(RepoMapper.class);
        when(repos.findAll()).thenReturn(List.of());
        SettingsMapper settings = mock(SettingsMapper.class);
        when(settings.maskRules()).thenReturn(List.of(rules));
        return new Sanitizer(repos, settings);
    }

    @Test
    void 바꿀_말이_잘못된_정규식_규칙은_내보내기를_멈춘다() {
        Sanitizer s = with(rule("ACME", "$회사", true));
        assertThatThrownBy(() -> s.sanitize("ACME 주문 화면 개선"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("내보내기를 멈췄습니다")
                .hasMessageContaining("ACME");
    }

    @Test
    void 끝에_혼자_남은_역슬래시와_없는_그룹_번호도() {
        assertThatThrownBy(() -> with(rule("ACME", "사내\\", true)).sanitize("ACME")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> with(rule("(AC)ME", "$2", true)).sanitize("ACME")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 맞는_말이_없으면_바꿀_말을_쓰지_않으므로_통과한다() {
        // 실제로 바꿀 것이 없으면 지울 말도 없다: 멈출 이유가 없다
        assertThat(with(rule("ACME", "$회사", true)).sanitize("주문 화면 개선")).contains("주문 화면 개선");
    }

    @Test
    void 올바른_규칙은_그대로_동작한다() {
        Sanitizer s = with(rule("(ACME)-(\\d+)", "고객사-$2", true), rule("사내포털", "사내 시스템", false), rule("price$", "금액 표시$", false));
        assertThat(s.sanitize("ACME-12 사내포털 price$")).isEqualTo("고객사-12 사내 시스템 금액 표시$");
        assertThat(with(rule("ACME", "\\$회사", true)).sanitize("ACME")).isEqualTo("$회사");
        assertThat(with(rule("ACME", null, true)).sanitize("ACME 주문")).isEqualTo(" 주문");
    }

    @Test
    void 저장할_때_찾을_말과_바꿀_말을_모두_검사한다() {
        assertThat(Sanitizer.problem("ACME", "$회사", true)).contains("바꿀 말");
        assertThat(Sanitizer.problem("ACME", "사내\\", true)).contains("바꿀 말");
        assertThat(Sanitizer.problem("(AC)ME", "$2", true)).contains("바꿀 말");
        assertThat(Sanitizer.problem("(?<c>AC)ME", "${x}", true)).contains("바꿀 말");
        assertThat(Sanitizer.problem("(AC", "x", true)).contains("정규식이 올바르지 않습니다");
        assertThat(Sanitizer.problem(" ", "x", false)).isNotNull();

        assertThat(Sanitizer.problem("(AC)ME", "$1", true)).isNull();
        assertThat(Sanitizer.problem("(?<c>AC)ME", "${c}사", true)).isNull();
        assertThat(Sanitizer.problem("ACME", "\\$회사", true)).isNull();
        assertThat(Sanitizer.problem("ACME", "$회사", false)).isNull(); // 정규식이 아니면 $ 도 글자 그대로
        assertThat(Sanitizer.problem("(?i)acme", "고객사", true)).isNull();
    }

    @Test
    void 화면에서_잘못된_규칙을_저장하지_않는다() {
        SettingsService svc = new SettingsService(mock(SettingsMapper.class), null, null, null, null, null, null, null);
        assertThatThrownBy(() -> svc.addMaskRule("ACME", "$회사", true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("바꿀 말");
    }
}
