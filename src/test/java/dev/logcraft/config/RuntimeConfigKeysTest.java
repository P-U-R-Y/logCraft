package dev.logcraft.config;

import dev.logcraft.mapper.UsageMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 설정 이름은 Keys 에 있는 것만 저장된다 (오타가 조용히 저장돼 설정이 먹지 않는 일을 막는다) */
class RuntimeConfigKeysTest {

    @Test
    void unknownKeysAreRefusedAndNothingIsSaved() {
        UsageMapper store = mock(UsageMapper.class);
        RuntimeConfig cfg = new RuntimeConfig(new AppProperties(null, null, null, null, null, null), store, false);
        var e = assertThrows(IllegalArgumentException.class,
                () -> cfg.save(Map.of(RuntimeConfig.Keys.EXPORT_TIME, "22:00", "export-tiem", "23:00")));
        assertTrue(e.getMessage().contains("export-tiem"));
        verify(store, never()).setSetting(anyString(), anyString());
    }

    @Test
    void knownKeysAreSavedWithThePrefix() {
        UsageMapper store = mock(UsageMapper.class);
        RuntimeConfig cfg = new RuntimeConfig(new AppProperties(null, null, null, null, null, null), store, false);
        cfg.save(Map.of(RuntimeConfig.Keys.THEME, " dark "));
        verify(store).setSetting("cfg.theme", "dark");
    }
}
