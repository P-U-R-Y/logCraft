package dev.logcraft;

import dev.logcraft.config.AlreadyRunning;
import dev.logcraft.config.AppHome;
import dev.logcraft.demo.DemoMode;
import org.springframework.boot.SpringApplication;
import java.util.List;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableAsync
@ConfigurationPropertiesScan
public class LogCraftApplication {
    public static void main(String[] args) throws Exception {
        startupProperties(args);
        // --demo: 가상 데이터로 둘러보기 (별도 폴더·포트, 실제 기록과 섞이지 않음)
        // 이미 켜진 데모의 폴더를 비우지 않게, 준비하기 전에 확인한다
        if (DemoMode.requested(args)) {
            AlreadyRunning.exitIfRunning(DemoMode.port(args), DemoMode.home());
            DemoMode.prepare();
        }
        AppHome.init(); // 데이터 폴더와 DB 위치를 먼저 정한다
        SpringApplication app = new SpringApplication(LogCraftApplication.class);
        app.addListeners(new AlreadyRunning());
        app.run(args);
    }

    /** 스프링보다 먼저 읽어야 하는 값. run.bat 뒤에 붙인 값은 java -jar 뒤로 가서 -D 가 되지 않으므로 --이름=값 도 받는다 */
    static final List<String> EARLY = List.of("logcraft.home", "logcraft.protect-data");

    static void startupProperties(String[] args) {
        for (String a : args) {
            for (String key : EARLY) {
                String prefix = "--" + key + "=";
                if (a.startsWith(prefix) && a.length() > prefix.length()) System.setProperty(key, a.substring(prefix.length()).trim());
            }
        }
    }
}
