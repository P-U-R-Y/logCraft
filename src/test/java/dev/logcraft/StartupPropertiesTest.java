package dev.logcraft;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StartupPropertiesTest {

    @AfterEach
    void clear() {
        System.clearProperty("logcraft.protect-data");
    }

    @Test
    void run_bat_뒤에_붙인_값도_스프링보다_먼저_읽는다() {
        String before = System.getProperty("logcraft.home");
        try {
            LogCraftApplication.startupProperties(new String[]{"--logcraft.home=D:\\data\\lc", "--logcraft.protect-data=false", "--other=1"});
            assertThat(System.getProperty("logcraft.home")).isEqualTo("D:\\data\\lc");
            assertThat(System.getProperty("logcraft.protect-data")).isEqualTo("false");
        } finally {
            if (before == null) System.clearProperty("logcraft.home");
            else System.setProperty("logcraft.home", before);
        }
    }

    @Test
    void 빈_값과_다른_이름은_무시() {
        LogCraftApplication.startupProperties(new String[]{"--logcraft.protect-data=", "--logcraft.protect-dataX=false"});
        assertThat(System.getProperty("logcraft.protect-data")).isNull();
    }
}
