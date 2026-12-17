package dev.careerlog;

import dev.careerlog.mapper.UsageMapper;
import dev.careerlog.service.UsageService;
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
}
