package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.service.AnalysisService;
import dev.logcraft.service.DataFolderService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** 모든 화면이 함께 쓰는 값: 데모 표시, 테마, 위쪽의 LLM 연결 오류·데이터 폴더 경고 */
@ControllerAdvice(annotations = Controller.class)
public class GlobalModelAdvice {

    private final AnalysisService analysis;
    private final RuntimeConfig cfg;
    private final DataFolderService dataFolder;
    private final boolean demo;

    public GlobalModelAdvice(AnalysisService analysis, RuntimeConfig cfg, DataFolderService dataFolder,
                             @Value("${app.demo:false}") boolean demo) {
        this.analysis = analysis;
        this.cfg = cfg;
        this.dataFolder = dataFolder;
        this.demo = demo;
    }

    /** 데모 모드면 모든 화면 위쪽에 알린다 */
    @ModelAttribute("demoMode")
    public boolean demoMode() {
        return demo;
    }

    /** 모든 화면의 <html data-theme> (system / light / dark) */
    @ModelAttribute("theme")
    public String theme() {
        return cfg.theme();
    }

    /** 모든 화면 위쪽에 LLM 연결 문제를 띄운다 */
    @ModelAttribute("engineError")
    public String engineError() {
        return analysis.lastEngineError();
    }

    /** 데이터 폴더가 동기화 폴더 안이거나 다른 사용자에게 열려 있으면 모든 화면 위쪽에 */
    @ModelAttribute("dataWarning")
    public String dataWarning() {
        return dataFolder.warning();
    }
}
