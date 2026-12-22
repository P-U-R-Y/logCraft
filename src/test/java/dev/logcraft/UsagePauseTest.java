package dev.logcraft;

import dev.logcraft.mapper.UsageMapper;
import dev.logcraft.service.UsageService;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class UsagePauseTest {

    @Test
    void rateLimitPauseSurvivesRestart() {
        Map<String, String> store = new HashMap<>();
        UsageMapper mapper = mock(UsageMapper.class);
        when(mapper.getSetting(anyString())).thenAnswer(i -> store.get(i.getArgument(0, String.class)));
        doAnswer(i -> store.put(i.getArgument(0), i.getArgument(1))).when(mapper).setSetting(anyString(), anyString());

        new UsageService(mapper).onRateLimit("weekly limit");
        UsageService afterRestart = new UsageService(mapper); // 새 인스턴스 = 프로그램을 다시 켠 것
        assertNotNull(afterRestart.pausedUntil());
        assertTrue(afterRestart.automaticBlockedReason().contains("사용량 한도"));

        afterRestart.resume();
        assertNull(afterRestart.pausedUntil());
    }

    @Test
    void 쉬기는_다음_날_저절로_풀린다() {
        Map<String, String> store = new HashMap<>();
        UsageMapper mapper = mock(UsageMapper.class);
        when(mapper.getSetting(anyString())).thenAnswer(i -> store.get(i.getArgument(0, String.class)));
        doAnswer(i -> store.put(i.getArgument(0), i.getArgument(1))).when(mapper).setSetting(anyString(), anyString());
        UsageService u = new UsageService(mapper);
        assertFalse(u.isManuallyPaused());
        u.setManualPause(true);
        assertTrue(new UsageService(mapper).isManuallyPaused(), "다시 켜도 오늘은 유지");
        store.put(UsageService.MANUAL_PAUSE, java.time.LocalDate.now().toString());   // 하루가 지난 셈
        assertFalse(u.isManuallyPaused());

        store.put(UsageService.MANUAL_PAUSE, "true");   // 예전 버전의 끝없는 일시정지도 오늘까지만
        assertTrue(u.isManuallyPaused());
        assertEquals(java.time.LocalDate.now().plusDays(1).toString(), store.get(UsageService.MANUAL_PAUSE));
        u.setManualPause(false);
        assertFalse(u.isManuallyPaused());
    }
}
