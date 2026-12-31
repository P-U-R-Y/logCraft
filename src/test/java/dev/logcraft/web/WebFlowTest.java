package dev.logcraft.web;

import dev.logcraft.config.AccessToken;
import dev.logcraft.config.AppHome;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.mapper.DocTemplateMapper;
import dev.logcraft.mapper.DocumentMapper;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.Repo;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.service.SetupService;
import dev.logcraft.domain.MaskRule;
import dev.logcraft.service.SecurityAudit;
import dev.logcraft.mapper.SettingsMapper;
import dev.logcraft.mapper.UsageMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 화면 요청을 끝까지 따라가는 안전망. 구조를 정리해도(컨트롤러 → 서비스) 사용자가 보는 동작이
 * 그대로인지를 이 테스트로 확인한다. 데모 데이터(가상의 shop-api 저장소)로 돈다.
 */
@SpringBootTest(properties = {"app.demo=true", "app.open-browser=false", "app.scan.scan-on-startup=false", "logcraft.test=web"})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.MethodName.class)
class WebFlowTest {

    static {
        try {
            Path home = Files.createTempDirectory("logcraft-web");
            System.setProperty("logcraft.home", home.toString());
            System.clearProperty("logcraft.db");
            AppHome.init();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired RuntimeConfig cfg;
    @Autowired SettingsMapper settings;
    @Autowired UsageMapper usageStore;
    @Autowired WorkItemMapper items;
    @Autowired RepoMapper repos;
    @Autowired NoteMapper notes;
    @Autowired DocumentMapper docs;
    @Autowired DocTemplateMapper templates;
    @Autowired SecurityAudit audit;
    @Value("${server.port}") int port;

    /** 토큰 쿠키를 가진 브라우저처럼 Host 와 쿠키를 붙인다 (LocalOnlyFilter: 이 PC 주소 + 접근 토큰) */
    private MockHttpServletRequestBuilder get(String url) {
        return MockMvcRequestBuilders.get(url).header("Host", "127.0.0.1:" + port).cookie(tokenCookie());
    }

    private MockHttpServletRequestBuilder post(String url) {
        return MockMvcRequestBuilders.post(url).header("Host", "127.0.0.1:" + port).cookie(tokenCookie());
    }

    private jakarta.servlet.http.Cookie tokenCookie() {
        return new jakarta.servlet.http.Cookie("logcraft_token_" + port, AppHome.accessToken().value());
    }

    /** 이 서버 화면에서 보낸 POST (Origin 검사 통과) */
    private MockHttpServletRequestBuilder form(String url, String... kv) {
        MockHttpServletRequestBuilder b = post(url).header("Origin", "http://127.0.0.1:" + port);
        for (int i = 0; i + 1 < kv.length; i += 2) b.param(kv[i], kv[i + 1]);
        return b;
    }

    private ResultActions okFlash(MockHttpServletRequestBuilder req, String redirect, String text) throws Exception {
        return mvc.perform(req).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(redirect))
                .andExpect(flash().attribute("ok", containsString(text)));
    }

    private ResultActions errorFlash(MockHttpServletRequestBuilder req, String redirect, String text) throws Exception {
        return mvc.perform(req).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(redirect))
                .andExpect(flash().attribute("error", containsString(text)));
    }

    /** 보이는 글자가 같은 버튼들이 서로 다른 이름으로 읽히고, 그 이름에 보이는 글자가 들어 있는지 */
    private static void assertNamesDiffer(String html, String shown) {
        List<String> names = java.util.regex.Pattern.compile("<button\\b[^>]*?(?:aria-label=\"([^\"]*)\")?>" + shown + "</button>").matcher(html).results().map(m -> m.group(1) == null ? shown : m.group(1)).toList();
        assertTrue(names.size() > 1, shown + " " + names);
        assertEquals(names.size(), names.stream().distinct().count(), names.toString());
        assertTrue(names.stream().allMatch(n -> n.contains(shown)), names.toString());
    }

    /** 줄마다 있는 같은 칸들이 서로 다른 이름으로 읽히고, 그 이름에 보이는 글자가 들어 있는지 */
    private static void assertFieldNamesDiffer(String html, String field, String shown) {
        List<String> names = java.util.regex.Pattern.compile("<(?:input|textarea)\\b[^>]*\\sname=\"" + field + "\"[^>]*>").matcher(html).results()
                .map(m -> java.util.regex.Pattern.compile("\\saria-label=\"([^\"]*)\"").matcher(m.group()).results().map(x -> x.group(1)).findFirst().orElse("")).toList();
        assertTrue(names.size() > 1, field + " " + names);
        assertEquals(names.size(), names.stream().distinct().count(), field + " " + names);
        assertTrue(names.stream().allMatch(n -> n.contains(shown)), field + " " + names);
    }

    private long firstItem() {
        return items.listPage(null, null, null, 1, 0).get(0).id;
    }

    // ------------------------------------------------------------------ 화면
    @Nested
    class Pages {
        @Test
        void everyScreenOpensWithItsView() throws Exception {
            String[][] pages = {{"/", "assistant"}, {"/timeline", "timeline"}, {"/work-items", "work-items"},
                    {"/questions", "questions"}, {"/documents", "documents"}, {"/usage", "usage"},
                    {"/repos", "repos"}, {"/settings", "settings"}, {"/export/preview", "export-preview"}};
            for (String[] p : pages) {
                mvc.perform(get(p[0])).andExpect(status().isOk()).andExpect(view().name(p[1]));
            }
        }

        @Test
        void activitySummaryCountsWhatIsRecorded() throws Exception {
            // 데모 데이터: 저장소 1개, 커밋 14개, 작업 4개
            mvc.perform(get("/usage")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("활용 요약")))
                    .andExpect(content().string(containsString("저장소 1개의 커밋 14건")))
                    .andExpect(model().attributeExists("act"));
        }

        @Test
        void effectCardShowsBasisAndRunsAStopwatch() throws Exception {
            mvc.perform(get("/usage")).andExpect(status().isOk()).andExpect(content().string(containsString("id=\"effect\"")))
                    .andExpect(content().string(containsString("AI 글을 그대로 쓴 비율"))).andExpect(content().string(containsString("화면을 연 날")));
            mvc.perform(get("/api/effect?repo=1")).andExpect(jsonPath("$.metrics", hasSize(6))).andExpect(jsonPath("$.metrics[0].raw.trials").value(0))
                    .andExpect(jsonPath("$.metrics[0].definition").isString()).andExpect(jsonPath("$.allRepositories").value(false));
            String from = java.time.LocalDate.now().minusYears(1).toString(), to = java.time.LocalDate.now().toString();
            errorFlash(form("/usage/trials", "from", to, "to", from), "/usage#effect", "늦습니다");
            // 이미 확정한 기간은 logCraft로 할 일이 끝나 있어 비교가 되지 않는다
            var confirmed = items.list(null, "CONFIRMED").stream().map(w -> w.id).toList();
            items.setStatus(firstItem(), "CONFIRMED");
            errorFlash(form("/usage/trials", "repoId", "", "from", from, "to", to), "/usage#effect", "이미 확정한 작업");
            items.list(null, "CONFIRMED").forEach(w -> items.setStatus(w.id, "DRAFT"));
            okFlash(form("/usage/trials", "repoId", "", "from", from, "to", to), "/usage#effect", "손으로 먼저");
            mvc.perform(get("/usage")).andExpect(content().string(containsString("재는 중 (")));
            for (String[] b : new String[][]{{"끝", "끝"}, {"지우기", "지우기"}}) {
                mvc.perform(get("/usage")).andExpect(content().string(containsString("aria-label=\"모든 저장소 " + from + " ~ " + to + " 비교 " + b[0] + " (1번째)\">" + b[1] + "</button>")));
            }
            long id = ((dev.logcraft.service.EffectService.Report) mvc.perform(get("/usage")).andReturn().getModelAndView().getModel().get("effect")).trials().get(0).id;
            okFlash(form("/usage/trials/" + id + "/next"), "/usage#effect", "이제 같은 기간을 logCraft로");
            mvc.perform(get("/usage")).andExpect(content().string(containsString(" 비교 logCraft로 시작 (1번째)\">logCraft로 시작</button>")));
            okFlash(form("/usage/trials/" + id + "/next"), "/usage#effect", "재기 시작했습니다");
            okFlash(form("/usage/trials/" + id + "/next"), "/usage#effect", "비교 한 번을 마쳤습니다");
            okFlash(form("/usage/trials/" + id + "/delete"), "/usage#effect", "지웠습니다");
            errorFlash(form("/usage/trials/" + id + "/next"), "/usage#effect", "");
            confirmed.forEach(w -> items.setStatus(w, "CONFIRMED"));
        }

        @Test
        void dataFolderStatusOnSettings() throws Exception {
            // 테스트 데이터 폴더(임시 폴더)는 동기화 폴더 밖이고 본인만 열 수 있다: 경고 없이 상태만
            mvc.perform(get("/settings")).andExpect(status().isOk())
                    .andExpect(model().attribute("dataHome", AppHome.home().toString()))
                    .andExpect(model().attributeExists("dataAccess", "dataDbDir"))
                    .andExpect(model().attribute("dataSync", nullValue()))
                    .andExpect(model().attribute("dataWarning", nullValue()))
                    .andExpect(content().string(containsString("데이터 폴더")))
                    .andExpect(content().string(not(containsString("원본 기록 보호"))));
        }

        @Test
        void detailScreens() throws Exception {
            mvc.perform(get("/work-items/" + firstItem())).andExpect(status().isOk()).andExpect(view().name("work-item"))
                    .andExpect(model().attributeExists("w", "commits", "notes"));
            long doc = docs.findAll().get(0).id;
            mvc.perform(get("/documents/" + doc)).andExpect(status().isOk()).andExpect(view().name("document"))
                    .andExpect(model().attributeExists("d", "html", "sources", "languages"));
        }

        @Test
        void homeShowsStatusNumbers() throws Exception {
            mvc.perform(get("/")).andExpect(model().attribute("counts", hasEntry("DONE", 14L)))
                    .andExpect(model().attribute("itemCount", 4L))
                    .andExpect(model().attributeExists("autoToday", "autoLimit", "quickPrompts", "history"));
        }

        /** 상태 한 줄과 버튼이 서로 다른 말을 한다: 상태는 지금 어떤지, 버튼은 누르면 무엇을 하는지 */
        @Test
        void autoStateIsSeparateFromTheButton() throws Exception {
            mvc.perform(get("/")).andExpect(content().string(containsString("자동 분석: ")))
                    .andExpect(content().string(containsString("오늘은 쉬기")));
            mvc.perform(form("/usage/pause", "paused", "true", "back", "/")).andExpect(redirectedUrl("/"));
            try {
                mvc.perform(get("/api/status")).andExpect(jsonPath("$.autoLevel").value("wait")).andExpect(jsonPath("$.autoLabel").value("오늘은 쉼"));
                mvc.perform(get("/")).andExpect(content().string(containsString("지금 다시 시작")));
            } finally {
                mvc.perform(form("/usage/pause", "paused", "false", "back", "/"));
            }
            mvc.perform(get("/api/status")).andExpect(jsonPath("$.autoLabel").value(not("오늘은 쉼")));
        }

        @Test
        void homeShowsWhatIsLeftToDoInsteadOfTheSetupList() throws Exception {
            mvc.perform(get("/")).andExpect(content().string(containsString("id=\"todo\"")))
                    .andExpect(content().string(containsString("질문에 답하기")))
                    .andExpect(content().string(not(containsString("<h2>시작하기</h2>"))))
                    .andExpect(content().string(not(containsString("자동으로 켤까요"))));   // 데모·Windows 밖에서는 묻지 않는다
            mvc.perform(post("/api/open").header(AccessToken.HEADER, AppHome.accessToken().value()))
                    .andExpect(jsonPath("$.version").isString()).andExpect(jsonPath("$.url").value(containsString("/?token=")))
                    .andExpect(jsonPath("$.url").value(not(containsString(AppHome.accessToken().value()))));
        }

        @Test
        void failedExportIsShownOnHomeUntilItSucceeds() throws Exception {
            java.nio.file.Path dir = Files.createTempDirectory("exp");
            Files.createDirectories(dir.resolve(".git"));
            cfg.save(java.util.Map.of("export-path", dir.toString()));
            var log = new dev.logcraft.domain.ExportLog();
            log.status = "FAILED";
            log.message = "원격에 연결하지 못했습니다";
            log.files = "[]";
            try {
                settings.addExportLog(log);
                mvc.perform(get("/")).andExpect(content().string(containsString("마지막 내보내기가 실패했습니다")))
                        .andExpect(content().string(containsString("원격에 연결하지 못했습니다")));
                log.status = "PUSHED";
                settings.addExportLog(log);
                mvc.perform(get("/")).andExpect(content().string(not(containsString("마지막 내보내기가 실패했습니다"))));
            } finally {
                cfg.save(java.util.Map.of("export-path", ""));
            }
        }

        @Test
        void settingsScreenModel() throws Exception {
            mvc.perform(get("/settings")).andExpect(model().attributeExists("emails", "rules", "exports", "engine",
                    "engines", "engineLabels", "probe", "backups", "oldPrompt", "prompts"));
        }

        @Test
        void listFiltersAndPaging() throws Exception {
            mvc.perform(get("/timeline").param("page", "1").param("q", "주문")).andExpect(status().isOk())
                    .andExpect(model().attributeExists("pg", "commits", "repos", "f"));
            mvc.perform(get("/work-items").param("status", "CONFIRMED")).andExpect(status().isOk());
        }
    }

    // ------------------------------------------------------------------ 오류 화면
    @Nested
    class Errors {
        @Test
        void missingThingsAre404() throws Exception {
            mvc.perform(get("/work-items/9999")).andExpect(status().isNotFound()).andExpect(view().name("error"))
                    .andExpect(model().attribute("message", containsString("찾을 수 없습니다")));
            mvc.perform(get("/documents/9999")).andExpect(status().isNotFound()).andExpect(view().name("error"));
        }

        @Test
        void malformedValuesAre400() throws Exception {
            mvc.perform(get("/work-items/abc")).andExpect(status().isBadRequest()).andExpect(view().name("error"));
            mvc.perform(get("/timeline").param("page", "abc")).andExpect(status().isBadRequest());
            mvc.perform(get("/timeline").param("from", "2026-13-45")).andExpect(status().isBadRequest());
        }

        @Test
        void apiErrorsAreJson() throws Exception {
            mvc.perform(get("/api/documents/9999")).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error", containsString("찾을 수 없습니다")));
        }

        @Test
        void backupNamesCannotEscapeTheFolder() throws Exception {
            mvc.perform(get("/backups/..%2F..%2Fsecret.zip")).andExpect(status().isNotFound());
        }
    }

    // ------------------------------------------------------------------ 보안
    @Nested
    class Security {
        @Test
        void requestsFromOtherSitesAreRefused() throws Exception {
            mvc.perform(post("/settings/theme").param("theme", "dark").header("Origin", "http://evil.example"))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/settings/theme").param("theme", "dark").header("Origin", "null"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void onlyLocalHostNames() throws Exception {
            mvc.perform(MockMvcRequestBuilders.get("/").header("Host", "evil.example")).andExpect(status().isForbidden());
            mvc.perform(MockMvcRequestBuilders.get("/")).andExpect(status().isForbidden()); // Host 없음
        }

        @Test
        void refusedRequestsAreRecordedAndShown() throws Exception {
            long before = audit.sinceStart(SecurityAudit.Kind.CROSS_SITE_REJECTED);
            mvc.perform(post("/settings/theme").param("theme", "dark").header("Origin", "http://evil.example\r\nforged"))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/settings/theme").param("theme", "dark").header("Sec-Fetch-Site", "cross-site"))
                    .andExpect(status().isForbidden());
            assertEquals(before + 2, audit.sinceStart(SecurityAudit.Kind.CROSS_SITE_REJECTED));
            mvc.perform(MockMvcRequestBuilders.get("/").header("Host", "rebind.example:18080")).andExpect(status().isForbidden());
            mvc.perform(get("/settings")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("다른 사이트의 변경 요청 차단")))
                    .andExpect(content().string(containsString("다른 주소로 온 요청 차단")))
                    .andExpect(content().string(containsString("POST /settings/theme (Sec-Fetch-Site=cross-site)")))
                    .andExpect(content().string(not(containsString("evil.example\r\n"))));
        }

        @Test
        void accessTokenIsRequired() throws Exception {
            String token = AppHome.accessToken().value();
            var plain = MockMvcRequestBuilders.get("/").header("Host", "127.0.0.1:" + port);
            // 토큰 없이: 여는 방법 안내 (이 PC 의 다른 사용자라도 기록을 볼 수 없다)
            mvc.perform(plain).andExpect(status().isUnauthorized())
                    .andExpect(content().string(containsString("이 브라우저로는 아직 열 수 없습니다")))
                    .andExpect(content().string(not(containsString(token))));
            // 백업(=DB 전체) 내려받기도 막힌다
            mvc.perform(MockMvcRequestBuilders.get("/backups/x.zip").header("Host", "127.0.0.1:" + port)).andExpect(status().isUnauthorized());
            mvc.perform(MockMvcRequestBuilders.get("/api/status").header("Host", "127.0.0.1:" + port))
                    .andExpect(status().isUnauthorized()).andExpect(content().string(containsString(AccessToken.HEADER)));
            // 화면 파일은 토큰 없이도 (안내 화면 모양)
            mvc.perform(MockMvcRequestBuilders.get("/app.css").header("Host", "127.0.0.1:" + port)).andExpect(status().isOk());

            // 프로그램이 연 주소: 쿠키를 저장하고 토큰을 뺀 주소로 다시 연다
            mvc.perform(MockMvcRequestBuilders.get("/timeline?q=a&token=" + token + "&page=2").header("Host", "127.0.0.1:" + port))
                    .andExpect(status().isSeeOther())
                    .andExpect(header().string("Location", "/timeline?q=a&page=2"))
                    .andExpect(header().string("Set-Cookie", containsString("logcraft_token_" + port + "=" + token)))
                    .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                    .andExpect(header().string("Set-Cookie", containsString("SameSite=Strict")));
            // 브라우저를 여는 명령줄에는 일회용 값만: 한 번 쓰면 끝이고, 쿠키에는 진짜 토큰이 들어간다
            String ticket = AppHome.accessToken().issueTicket();
            mvc.perform(MockMvcRequestBuilders.get("/?token=" + ticket).header("Host", "127.0.0.1:" + port))
                    .andExpect(status().isSeeOther())
                    .andExpect(header().string("Set-Cookie", containsString("logcraft_token_" + port + "=" + token)));
            mvc.perform(get("/?token=" + ticket)).andExpect(status().isSeeOther());   // 쿠키가 있으면 다시 열어도 막지 않는다
            // 훅·스크립트: 헤더
            mvc.perform(MockMvcRequestBuilders.post("/api/hooks/commit").header("Host", "127.0.0.1:" + port)
                    .header(AccessToken.HEADER, token).param("path", "/not/registered")).andExpect(status().isAccepted());

            long before = audit.sinceStart(SecurityAudit.Kind.TOKEN_REJECTED);
            mvc.perform(MockMvcRequestBuilders.get("/?token=" + ticket).header("Host", "127.0.0.1:" + port)).andExpect(status().isUnauthorized());
            mvc.perform(MockMvcRequestBuilders.get("/?token=wrong").header("Host", "127.0.0.1:" + port)).andExpect(status().isUnauthorized());
            mvc.perform(MockMvcRequestBuilders.post("/api/hooks/commit").header("Host", "127.0.0.1:" + port)
                    .header(AccessToken.HEADER, "wrong").param("path", "/x")).andExpect(status().isUnauthorized());
            mvc.perform(plain.cookie(new jakarta.servlet.http.Cookie("logcraft_token_" + port, "old"))).andExpect(status().isUnauthorized());
            assertEquals(before + 4, audit.sinceStart(SecurityAudit.Kind.TOKEN_REJECTED));
            // 다른 포트(데모)의 쿠키로는 안 열린다
            mvc.perform(MockMvcRequestBuilders.get("/").header("Host", "127.0.0.1:" + port)
                    .cookie(new jakarta.servlet.http.Cookie("logcraft_token_1", token))).andExpect(status().isUnauthorized());
        }

        @Test
        void securityHeaders() throws Exception {
            mvc.perform(get("/")).andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                    .andExpect(header().string("X-Frame-Options", "DENY"))
                    .andExpect(header().string("Referrer-Policy", "same-origin"));
        }
    }

    // ------------------------------------------------------------------ 설정
    @Nested
    class Settings {
        @Test
        void authorEmails() throws Exception {
            errorFlash(form("/settings/emails", "email", "not-an-email"), "/settings", "이메일 형식이 아닙니다");
            okFlash(form("/settings/emails", "email", "New.Dev@Example.com"), "/settings", "추가했습니다");
            assertTrue(settings.authorEmails().contains("new.dev@example.com"), "소문자로 저장");
            okFlash(form("/settings/emails", "email", "new.dev@example.com"), "/settings", "이미 등록한 이메일");
            okFlash(form("/settings/emails/delete", "email", "new.dev@example.com", "back", "/repos#emails"), "/repos#emails", "지웠습니다");
            // 다른 사이트로 돌려보내는 back 은 무시하고 설정 화면으로
            okFlash(form("/settings/emails", "email", "a@b.cd", "back", "https://evil.example/"), "/settings", "추가했습니다");
        }

        @Test
        void maskRules() throws Exception {
            errorFlash(form("/settings/masks", "pattern", "(ab", "replacement", "x", "isRegex", "true"), "/settings#masks", "정규식");
            errorFlash(form("/settings/masks", "pattern", " ", "replacement", "x"), "/settings#masks", "찾을 말");
            okFlash(form("/settings/masks", "pattern", "  아크미  ", "replacement", "고객사"), "/settings#masks", "추가했습니다");
            assertTrue(settings.maskRules().stream().anyMatch(r -> r.pattern.equals("아크미")), "앞뒤 공백 정리");
            errorFlash(form("/settings/masks/bulk"), "/settings#masks", "하나 이상");
            okFlash(form("/settings/masks/bulk", "pick_0", "on", "term_0", "베타", "replacement_0", "사내 시스템"),
                    "/settings#masks", "1개를 추가");
            long id = settings.maskRules().stream().filter(r -> r.pattern.equals("베타")).findFirst().orElseThrow().id;
            okFlash(form("/settings/masks/" + id + "/delete"), "/settings", "지웠습니다");
        }

        /** 찾을 말이 같은 규칙도 저장되므로 바꿀 말과 정규식 여부까지 읽어야 구별된다 */
        @Test
        void maskRuleDeleteButtonsSayWhichRule() throws Exception {
            String[][] added = {{"감마", "사내 도구", "false"}, {"감마", "고객사 도구", "false"}, {"감마", "사내 도구", "true"}, {"델타 \"A&B\"", "", "false"}};
            for (String[] r : added) {
                okFlash(form("/settings/masks", "pattern", r[0], "replacement", r[1], "isRegex", r[2]), "/settings#masks", "추가했습니다");
            }
            try {
                for (String name : List.of("감마 규칙 삭제 (바꿀 말: 사내 도구)", "감마 규칙 삭제 (바꿀 말: 고객사 도구)",
                        "감마 정규식 규칙 삭제 (바꿀 말: 사내 도구)", "델타 &quot;A&amp;B&quot; 규칙 삭제 (바꿀 말: 없음)")) {
                    mvc.perform(get("/settings")).andExpect(content().string(containsString("aria-label=\"" + name + "\">삭제</button>")));
                }
            } finally {
                settings.maskRules().stream().filter(r -> r.pattern.equals("감마") || r.pattern.startsWith("델타"))
                        .forEach(r -> settings.removeMaskRule(r.id));
            }
        }

        @Test
        void brokenMaskRuleIsRejectedAndStopsExport() throws Exception {
            // 화면에서는 저장되지 않는다
            errorFlash(form("/settings/masks", "pattern", "주문", "replacement", "$회사", "isRegex", "true"), "/settings#masks", "바꿀 말");
            // 예전 버전에서 검사 없이 저장된 규칙: 설정 화면에 표시되고, 내보내기(미리보기)는 멈춘다
            MaskRule bad = new MaskRule();
            bad.pattern = "주문";
            bad.replacement = "$회사";
            bad.isRegex = true;
            // 규칙은 걸리는 말이 있을 때만 실패한다. 데모 문서에 그 말이 있는지에 기대지 않게 문서를 따로 만든다
            Document d = new Document();
            d.type = "REPORT";
            d.typeLabel = "업무 보고";
            d.title = "깨진 규칙 확인";
            d.contentMd = "# 깨진 규칙 확인\n\n주문 목록 조회를 고쳤다";
            d.lang = "ko";
            try {
                settings.addMaskRule(bad);
                docs.insert(d);
                docs.setExportable(d.id, true);
                mvc.perform(get("/settings")).andExpect(status().isOk())
                        .andExpect(content().string(containsString("동작하지 않는 규칙이 있어 내보내기가 멈춥니다")));
                mvc.perform(get("/export/preview"))
                        .andExpect(content().string(containsString("내보내기를 멈췄습니다")));
            } finally {
                settings.maskRules().stream().filter(r -> "$회사".equals(r.replacement)).forEach(r -> settings.removeMaskRule(r.id));
                if (d.id != null) docs.delete(d.id);
            }
            mvc.perform(get("/settings")).andExpect(content().string(not(containsString("동작하지 않는 규칙"))));
        }

        @Test
        void runtimeSettingsAreValidated() throws Exception {
            errorFlash(form("/settings/runtime", "export-time", "25시"), "/settings", "23:00");
            errorFlash(form("/settings/runtime", "commit-engine", "gpt-x"), "/settings", "알 수 없는 엔진");
            errorFlash(form("/settings/runtime", "batch-size", "abc"), "/settings", "1~50");
            errorFlash(form("/settings/runtime", "export-path", "/no/such/dir"), "/settings", "내보내기 폴더가 없습니다");
            okFlash(form("/settings/runtime", "export-time", "22:30", "batch-size", "7", "export-enabled", "on"),
                    "/settings", "설정을 저장했습니다");
            assertEquals("22:30", cfg.exportTime());
            assertEquals("true", usageStore.getSetting("cfg.export-enabled"), "체크한 칸은 true 로 저장");
            assertEquals("false", usageStore.getSetting("cfg.export-push"), "체크하지 않은 칸은 false");
            assertFalse(cfg.exportEnabled(), "내보내기 저장소를 정하지 않았으면 켜도 동작하지 않음");
        }

        @Test
        void theme() throws Exception {
            mvc.perform(form("/settings/theme", "theme", "dark").header("X-Requested-With", "fetch")).andExpect(status().isNoContent());
            assertEquals("dark", cfg.theme());
            mvc.perform(form("/settings/theme", "theme", "light").header("Referer", "http://127.0.0.1:" + port + "/timeline?page=2"))
                    .andExpect(redirectedUrl("/timeline?page=2"));
            mvc.perform(form("/settings/theme", "theme", "system").header("Referer", "http://evil.example//x"))
                    .andExpect(redirectedUrl("/"));
            mvc.perform(form("/settings/theme", "theme", "pink").header("X-Requested-With", "fetch")).andExpect(status().isBadRequest());
            mvc.perform(get("/")).andExpect(model().attribute("theme", "system"));
        }

        @Test
        void aiConnection() throws Exception {
            okFlash(form("/settings/ai/detect"), "/settings#ai", "");
            okFlash(form("/settings/llm-test"), "/settings", "AI 응답");
        }

        @Test
        void backups() throws Exception {
            okFlash(form("/backups"), "/settings", "백업을 만들었습니다");
        }

        @Test
        void restoringABackup() throws Exception {
            okFlash(form("/backups"), "/settings", "백업을 만들었습니다");
            mvc.perform(get("/settings")).andExpect(content().string(containsString(".zip(으)로 되돌리기\"")));
            errorFlash(form("/backups/restore", "name", "logcraft-20260101-000000.zip"), "/settings#data", "데모는");

            Path dir = Files.createDirectories(AppHome.home().resolve("restore"));
            Files.writeString(dir.resolve("state"), "phase=READY\nname=logcraft-20260101-000000.zip\n");
            mvc.perform(get("/settings")).andExpect(content().string(containsString("프로그램을 껐다 켜면 되돌립니다")));
            okFlash(form("/backups/restore/cancel"), "/settings#data", "취소했습니다");
            mvc.perform(get("/settings")).andExpect(content().string(not(containsString("프로그램을 껐다 켜면 되돌립니다"))));

            for (boolean ok : new boolean[]{true, false}) {
                Files.writeString(dir.resolve("result"), "ok=" + ok + "\nname=a.zip\nbackup=b.zip\nmessage=disk\n");
                String said = ok ? "백업으로 되돌렸습니다" : "백업으로 되돌리지 못했습니다";
                mvc.perform(get("/settings")).andExpect(status().isOk()).andExpect(content().string(containsString(said)));
                mvc.perform(get("/")).andExpect(content().string(containsString(said)));
                mvc.perform(form("/backups/restore/dismiss")).andExpect(redirectedUrl("/settings#data"));
                mvc.perform(get("/")).andExpect(content().string(not(containsString(said))));
            }
        }

        @Test
        void exportPreviewWithoutTargetSaysItCannotCompare() throws Exception {
            long doc = docs.findAll().get(0).id;
            docs.setExportable(doc, true);
            try {
                mvc.perform(get("/export/preview")).andExpect(model().attribute("compared", false))
                        .andExpect(content().string(containsString("비교하지 못했습니다")));
            } finally {
                docs.setExportable(doc, false);
            }
        }

        /** AI 가 작업을 빠뜨려도 문장만 읽어서는 알 수 없다: 세어서 보여 준다 */
        @Test
        void showsWhatTheDocumentLeavesOut() throws Exception {
            dev.logcraft.domain.Document d = docs.findAll().get(0);
            List<Long> all = items.findInPeriod(d.periodFrom, d.periodTo, false, false).stream().map(w -> w.id).toList();
            assertTrue(all.size() >= 2);
            jdbc.update("DELETE FROM document_source WHERE document_id = ?", d.id);
            all.forEach(w -> docs.insertSource(d.id, w));
            mvc.perform(get("/documents/" + d.id)).andExpect(content().string(allOf(containsString("빠진 일 확인"), containsString("<b>모두</b> 문서에"),
                    not(containsString("문서에 없는 작업")))));
            jdbc.update("DELETE FROM document_source WHERE document_id = ? AND work_item_id = ?", d.id, all.get(0));
            mvc.perform(get("/documents/" + d.id)).andExpect(content().string(allOf(containsString("문서에 없는 작업 1개"),
                    containsString(items.find(all.get(0)).title), containsString("기록할 일이 아니라고 본 커밋"))));
        }

        @Test
        void documentsAreExportedOnlyWhenMarked() throws Exception {
            long doc = docs.findAll().get(0).id;
            String url = "/documents/" + doc;
            mvc.perform(get("/export/preview")).andExpect(content().string(containsString("내보낼 것이 없습니다")));
            // 내보내기를 쓰지 않는 사람에게는 버튼을 보여 주지 않는다
            mvc.perform(get(url)).andExpect(content().string(not(containsString("내보내기 포함"))));
            okFlash(form(url + "/exportable", "value", "true"), url, "내보내기에 포함했습니다");
            mvc.perform(get(url)).andExpect(content().string(containsString("내보내기 제외")));
            mvc.perform(get("/export/preview")).andExpect(content().string(containsString("documents/")));
            okFlash(form(url + "/exportable", "value", "false"), url, "내보내기에서 제외했습니다");
            errorFlash(form("/documents/9999/exportable", "value", "true"), "/documents/9999", "");
        }
    }

    // ------------------------------------------------------------------ 작업·질문
    @Nested
    class WorkItems {
        @Test
        void confirmAndGoToTheNextDraft() throws Exception {
            List<Long> all = items.list(null, null).stream().map(w -> w.id).toList();
            all.forEach(id -> items.setStatus(id, "DRAFT"));
            okFlash(form("/work-items/" + all.get(0) + "/confirm", "value", "true", "next", "true"), "/work-items/" + all.get(1), "다음 초안");
            // 건너뛰기를 거듭하면 모든 초안을 한 번씩 보고 처음으로 돌아온다 (앞의 두 개만 오가지 않는다)
            List<Long> seen = new ArrayList<>();
            for (long at = all.get(1); !seen.contains(at); ) {
                seen.add(at);
                at = (Long) mvc.perform(get("/work-items/" + at)).andReturn().getModelAndView().getModel().get("nextDraft");
            }
            assertEquals(all.subList(1, all.size()), seen);
            for (Long id : all.subList(2, all.size())) items.setStatus(id, "CONFIRMED");
            okFlash(form("/work-items/" + all.get(1) + "/confirm", "value", "true", "next", "true"), "/work-items", "모두 봤습니다");
            assertEquals(all.size(), items.count(null, "CONFIRMED"));
            all.forEach(id -> items.setStatus(id, "DRAFT"));
            String title = items.find(all.get(0)).title;
            mvc.perform(get("/work-items").param("q", title.toUpperCase())).andExpect(content().string(containsString(title)));
        }

        @Test
        void unknownQuestionIsClosedWithoutBeingAskedAgain() throws Exception {
            var n = new dev.logcraft.domain.WorkItemNote();
            n.workItemId = firstItem();
            n.question = "얼마나 빨라졌나요?";
            notes.insert(n);
            int before = notes.findOpen().size();
            okFlash(form("/questions", "answer_" + n.id + "_" + n.workItemId, " ", "skip", String.valueOf(n.id)), "/questions", "1개를 모름으로");
            assertEquals(before - 1, notes.findOpen().size());
            assertTrue(notes.findByWorkItem(n.workItemId).stream().anyMatch(x -> x.id.equals(n.id) && x.dismissedAt != null), "남겨 두어야 다시 묻지 않는다");
            errorFlash(form("/questions", "answer_" + n.id + "_" + n.workItemId, ""), "/questions", "모름");
            notes.answer(n.id, "2.1초 → 0.4초");   // 나중에 알게 되면 답할 수 있다
            assertTrue(notes.findByWorkItem(n.workItemId).stream().anyMatch(x -> x.id.equals(n.id) && x.isAnswered() && x.dismissedAt == null));
            notes.delete(n.id);
        }

        @Test
        void bulkActions() throws Exception {
            long id = firstItem();
            okFlash(form("/work-items/bulk", "action", "confirm", "ids", String.valueOf(id)), "/work-items", "작업 1개를 바꿨습니다");
            assertTrue(items.find(id).isConfirmed());
            okFlash(form("/work-items/bulk", "action", "draft", "ids", String.valueOf(id)), "/work-items", "작업 1개를 바꿨습니다");
            assertFalse(items.find(id).isConfirmed());
            errorFlash(form("/work-items/bulk", "action", "confirm"), "/work-items", "");
        }

        @Test
        void mergeNeedsTwo() throws Exception {
            errorFlash(form("/work-items/merge", "ids", String.valueOf(firstItem())), "/work-items", "");
        }

        @Test
        void editValidation() throws Exception {
            long id = firstItem();
            errorFlash(form("/work-items/" + id, "title", " "), "/work-items/" + id, "제목");
            errorFlash(form("/work-items/" + id + "/memo", "memo", " "), "/work-items/" + id, "");
        }

        @Test
        void answerQuestion() throws Exception {
            var open = notes.findOpen().get(0);
            long noteId = open.id;
            okFlash(form("/notes/" + noteId + "/answer", "answer", "3분", "workItemId", String.valueOf(open.workItemId)),
                    "/work-items/" + open.workItemId, "답을 저장했습니다");
            assertEquals("3분", notes.findByWorkItem(open.workItemId).stream()
                    .filter(n -> n.id == noteId).findFirst().orElseThrow().answer);
        }

        /** 직접 남긴 메모는 질문 칸이 모두 같아 몇 번째인지까지 읽어야 구별된다 */
        @Test
        void rowButtonsSayWhichCommitAndNote() throws Exception {
            long id = firstItem();
            List<Long> before = notes.findByWorkItem(id).stream().map(n -> n.id).toList();
            for (int i = 0; i < 2; i++) okFlash(form("/work-items/" + id + "/memo", "memo", "메모 " + i), "/work-items/" + id, "");
            try {
                String html = mvc.perform(get("/work-items/" + id)).andReturn().getResponse().getContentAsString();
                for (String shown : List.of("이 작업에서 빼기", "답 저장", "질문 삭제")) assertNamesDiffer(html, shown);
                assertFieldNamesDiffer(html, "answer", "답 (");
                assertTrue(html.contains("직접 남긴 메모 질문 삭제 ("));
            } finally {
                notes.findByWorkItem(id).stream().filter(n -> !before.contains(n.id)).forEach(n -> notes.delete(n.id));
            }
            assertNamesDiffer(mvc.perform(get("/timeline")).andReturn().getResponse().getContentAsString(), "다시 분석");
        }

        /** 제목이 같은 작업도 있을 수 있어 화면에 보이는 W번호까지 읽는다 */
        @Test
        void checkboxesSayWhichItemAndQuestion() throws Exception {
            String html = mvc.perform(get("/work-items")).andReturn().getResponse().getContentAsString();
            assertFieldNamesDiffer(html, "ids", "고르기");
            assertTrue(html.contains(" (W" + firstItem() + ") 고르기\""));
            assertTrue(html.contains("data-check-all=\"ids\" aria-label=\"보이는 작업 모두 고르기\""));

            List<dev.logcraft.domain.WorkItemNote> added = new ArrayList<>();
            try {
                for (var w : items.listPage(null, null, null, 2, 0)) {
                    var n = new dev.logcraft.domain.WorkItemNote();
                    n.workItemId = w.id;
                    n.question = "얼마나 줄었나요?";
                    notes.insert(n);
                    added.add(n);
                }
                assertFieldNamesDiffer(mvc.perform(get("/questions")).andReturn().getResponse().getContentAsString(), "skip", "모름 — 다시 묻지 않기");
            } finally {
                added.forEach(n -> notes.delete(n.id));
            }
        }

        @Test
        void summarizeRunsInBackground() throws Exception {
            okFlash(form("/work-items/" + firstItem() + "/summarize"), "/work-items/" + firstItem(), "");
        }
    }

    // ------------------------------------------------------------------ 문서
    @Nested
    class Documents {
        @Test
        void generateTranslateEditDelete() throws Exception {
            errorFlash(form("/documents", "type", "REPORT", "lang", "xx"), "/documents", "지원하지 않는 언어");
            mvc.perform(form("/documents", "type", "REPORT", "lang", "en")).andExpect(status().is3xxRedirection())
                    .andExpect(flash().attributeExists("ok"));
            assertEquals("en", cfg.docLang(), "마지막 언어 기억");

            long doc = docs.findAll().get(0).id;
            errorFlash(form("/documents/" + doc + "/translate", "lang", "ko".equals(docs.find(doc).lang) ? "ko" : docs.find(doc).lang),
                    "/documents/" + doc, "옮길 언어");
            errorFlash(form("/documents/" + doc, "title", " ", "contentMd", "x"), "/documents/" + doc, "");
            okFlash(form("/documents/" + doc, "title", "고친 제목", "contentMd", "# 고친 제목\n\n본문"), "/documents/" + doc, "");
            assertEquals("고친 제목", docs.find(doc).title);
        }

        @Test
        void templates() throws Exception {
            errorFlash(form("/documents/templates", "name", " ", "instruction", "x"), "/documents", "");
        }

        /** 같은 이름의 종류도 저장되므로 몇 번째인지까지 읽어야 구별된다 */
        @Test
        void templateDeleteButtonsSayWhichTemplate() throws Exception {
            int had = templates.findAll().size();
            for (int i = 0; i < 2; i++) mvc.perform(form("/documents/templates", "name", "주간 \"A&B\"", "instruction", "짧게")).andExpect(flash().attributeExists("ok"));
            var added = templates.findAll().stream().filter(t -> t.name.equals("주간 \"A&B\"")).toList();
            try {
                assertEquals(2, added.size());
                for (int i = 1; i <= 2; i++) {
                    mvc.perform(get("/documents")).andExpect(content().string(containsString("aria-label=\"주간 &quot;A&amp;B&quot; 문서 종류 삭제 (" + (had + i) + "번째)\">삭제</button>")));
                }
            } finally {
                added.forEach(t -> templates.delete(t.id));
            }
        }
    }

    // ------------------------------------------------------------------ 저장소
    @Nested
    class Repos {
        /** 커밋 하나가 있는 저장소. 이메일은 저장소 설정에 적는다 (회사·개인 저장소마다 다른 경우) */
        private Path gitRepo(Path dir, String email) throws Exception {
            Files.createDirectories(dir);
            try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
                var c = g.getRepository().getConfig();
                c.setString("user", null, "email", email);
                c.setString("user", null, "name", "me");
                c.save();
                Files.writeString(dir.resolve("a.txt"), dir.toString());
                g.add().addFilepattern("a.txt").call();
                g.commit().setMessage("feat: first").setAuthor("me", email).setCommitter("me", email).setSign(false).call();
            }
            return dir;
        }

        private SetupService.Discovery discover(Path root) throws Exception {
            return (SetupService.Discovery) mvc.perform(get("/repos").param("discover", root.toString())).andExpect(status().isOk()).andReturn().getModelAndView().getModel().get("discovery");
        }

        private List<Repo> registered(Path root) {
            String prefix = root.toString().replace('\\', '/');
            return repos.findAll().stream().filter(r -> r.localPath.startsWith(prefix)).toList();
        }

        @Test
        void findsEveryRepositoryEvenWhenTheFolderItselfIsOne() throws Exception {
            Path root = gitRepo(Files.createTempDirectory("find").toRealPath().resolve("work"), "dev-a@example.com");
            gitRepo(root.resolve("team-a/backend"), "dev-a@example.com");
            gitRepo(root.resolve("team-b/backend"), "dev-b@example.com");
            gitRepo(root.resolve("shop,web"), "dev-a@example.com");
            Files.createDirectories(root.resolve("shop-wt"));
            Files.writeString(root.resolve("shop-wt/.git"), "gitdir: " + root.resolve(".git/worktrees/shop-wt"));
            Files.createDirectories(root.resolve("node_modules/lib/.git"));

            SetupService.Discovery d = discover(root);
            assertEquals(List.of("team-a/backend", "team-b/backend", "shop,web", ".", "shop-wt"), d.found().stream().map(SetupService.Found::folder).toList());
            assertEquals(4, d.found().stream().filter(SetupService.Found::suggested).count(), "내 커밋이 있는 저장소는 미리 고른다");
            assertFalse(d.found().get(4).selectable(), "worktree 는 원래 저장소와 커밋이 같다");

            // 한 개만 골라도 폴더 이름의 쉼표에서 쪼개지지 않는다
            okFlash(form("/repos/bulk", "paths", root.resolve("shop,web").toString()), "/repos", "저장소 1개를 등록했습니다");
            // 하나가 안 돼도 나머지는 등록하고, 저장소마다 다른 이메일을 모두 등록한다
            mvc.perform(form("/repos/bulk", "paths", root.toString(), "paths", root.resolve("team-a/backend").toString(),
                            "paths", root.resolve("team-b/backend").toString(), "paths", root.resolve("nope").toString()))
                    .andExpect(flash().attribute("ok", allOf(containsString("저장소 3개"), containsString("dev-b@example.com"))))
                    .andExpect(flash().attribute("error", allOf(containsString("등록하지 못한 것 1개"), containsString("nope"))));
            List<Repo> mine = registered(root);
            assertEquals(4, mine.size());
            assertEquals(4, mine.stream().map(r -> r.exportName).distinct().count(), "이름이 같으면 내보낼 때 한 파일로 섞인다");
            assertTrue(mine.stream().anyMatch(r -> r.name.equals("team-b/backend")));
            assertEquals(0, discover(root).selectable());

            // 옆에 새로 생긴 저장소를 알려 준다
            gitRepo(root.resolve("new-service"), "dev-a@example.com");
            mvc.perform(get("/repos")).andExpect(content().string(containsString("아직 등록하지 않은 저장소 1개")));

            // 고른 것 한 번에
            String[] ids = mine.stream().flatMap(r -> Stream.of("ids", String.valueOf(r.id))).toArray(String[]::new);
            okFlash(form("/repos/selected?action=deactivate", ids), "/repos", "저장소 4개를 바꿨습니다");
            assertTrue(registered(root).stream().noneMatch(r -> r.active));
            errorFlash(form("/repos/selected?action=deactivate"), "/repos", "하나 이상");
            for (Repo r : mine) okFlash(form("/repos/" + r.id + "/delete"), "/repos", "지웠습니다");
        }

        @Test
        void listIsPagedSearchableAndKeepsTheViewAfterAnAction() throws Exception {
            List<Long> added = new ArrayList<>();
            for (int i = 10; i < 35; i++) {
                Repo r = new Repo();
                r.name = "zz-page-" + i;
                r.localPath = "/nowhere/zz_page/" + i;
                r.exportName = r.name;
                repos.insert(r);
                added.add(r.id);
            }
            // 이름이 같은 저장소도 줄마다 다르게 읽힌다
            Repo twin = repos.find(added.get(1));
            twin.name = "zz-page-10";
            repos.update(twin);
            String html = mvc.perform(get("/repos?q=zz-page")).andReturn().getResponse().getContentAsString();
            for (String shown : List.of("스캔", "훅 설치", "저장", "건너뛰기", "저장소 삭제")) assertNamesDiffer(html, shown);
            String[][] fields = {{"ids", "고르기"}, {"name", "표시 이름"}, {"projectName", "프로젝트명"}, {"clientName", "고객사명 (내보낼 때 "}, {"exportName", "외부용 이름"}, {"myRole", "내 역할"},
                    {"backfillFrom", "이 날짜 이후 커밋만 모으기"}, {"periodStart", "참여 시작"}, {"periodEnd", "참여 종료"}, {"before", "대기 커밋 줄이기 — 이 날짜 이전은 분석하지 않음"}};
            String rows = html.substring(html.indexOf("<div class=\"repo\""), html.indexOf("id=\"emails\""));   // 아래의 등록 폼은 줄이 아니다
            for (String[] f : fields) assertFieldNamesDiffer(rows, f[0], f[1]);
            assertTrue(html.contains("저장소 삭제 (/nowhere/zz_page/10)\">저장소 삭제</button>"));
            long total = repos.count(null, null);
            mvc.perform(get("/repos")).andExpect(model().attribute("repos", hasSize(20))).andExpect(content().string(containsString("등록한 저장소 " + total + "개")));
            mvc.perform(get("/repos?q=ZZ-page&page=2")).andExpect(model().attribute("repos", hasSize(5)));
            mvc.perform(get("/repos?q=zz-page&page=99")).andExpect(model().attribute("repos", hasSize(5)));   // 없는 쪽이면 마지막 쪽
            mvc.perform(get("/repos?q=zz_page")).andExpect(model().attribute("repos", hasSize(20)));             // 경로도 찾는다
            mvc.perform(get("/repos?q=zz%25page")).andExpect(model().attribute("repos", hasSize(0)));            // % 는 글자 그대로
            String here = "http://127.0.0.1:" + port;
            long id = added.get(0);
            okFlash(form("/repos/" + id + "/toggle").header("Referer", here + "/repos?q=zz-page&page=2"), "/repos?q=zz-page&page=2", "비활성화");
            okFlash(form("/repos/" + id + "/toggle").header("Referer", here + "/timeline?page=2"), "/repos", "활성화");
            mvc.perform(get("/repos?state=nohook&q=zz-page")).andExpect(model().attribute("repos", hasSize(20)));
            added.forEach(repos::delete);
        }

        @Test
        void registrationAndEditing() throws Exception {
            errorFlash(form("/repos", "localPath", "/no/such/folder"), "/repos", "폴더가 없습니다");
            errorFlash(form("/repos/1/update", "name", "a".repeat(300), "exportName", "x"), "/repos", "200자");
            errorFlash(form("/repos/999/update", "name", "a", "exportName", "x"), "/repos", "찾을 수 없습니다");
            okFlash(form("/repos/1/toggle"), "/repos", "");
            okFlash(form("/repos/1/toggle"), "/repos", "");
        }
    }

    // ------------------------------------------------------------------ 사용량·분석·API
    @Nested
    class UsageAndApi {
        @Test
        void pauseAndResume() throws Exception {
            mvc.perform(form("/usage/pause", "paused", "true")).andExpect(status().is3xxRedirection());
            mvc.perform(get("/api/status")).andExpect(jsonPath("$.paused").value(true));
            mvc.perform(form("/usage/pause", "paused", "false")).andExpect(status().is3xxRedirection());
            mvc.perform(get("/api/status")).andExpect(jsonPath("$.paused").value(false));
        }

        @Test
        void statusApi() throws Exception {
            mvc.perform(get("/api/status")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.done").value(14)).andExpect(jsonPath("$.items").value(4))
                    .andExpect(jsonPath("$.autoLimit").isNumber()).andExpect(jsonPath("$.analyzing").isBoolean());
        }

        @Test
        void jsonApis() throws Exception {
            mvc.perform(get("/api/repos")).andExpect(jsonPath("$[0].exportName").value("shop-api"));
            mvc.perform(get("/api/jobs")).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
            long doc = docs.findAll().get(docs.findAll().size() - 1).id;
            mvc.perform(get("/api/documents/" + doc)).andExpect(jsonPath("$.document.id").value(doc))
                    .andExpect(jsonPath("$.sources").isArray());
        }

        @Test
        void statusApiKeepsItsShape() throws Exception {
            mvc.perform(get("/api/status")).andExpect(jsonPath("$.*", hasSize(14)))
                    .andExpect(jsonPath("$.pending").isNumber()).andExpect(jsonPath("$.failed").isNumber())
                    .andExpect(jsonPath("$.openQuestions").isNumber()).andExpect(jsonPath("$.autoToday").isNumber())
                    .andExpect(jsonPath("$.autoBlocked").isString()).andExpect(jsonPath("$.lastAnalyzedAt").isString());
        }

        @Test
        void moreJsonApis() throws Exception {
            mvc.perform(get("/api/commits").param("from", "2020-01-01")).andExpect(jsonPath("$", hasSize(14)));
            mvc.perform(form("/api/hooks/commit", "path", "/not/registered")).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.result").isString());
            long id = firstItem();
            mvc.perform(get("/api/work-items/" + id + "/questions")).andExpect(jsonPath("$").isArray());
            mvc.perform(MockMvcRequestBuilders.put("/api/work-items/" + id).header("Host", "127.0.0.1:" + port).cookie(tokenCookie())
                            .header("Origin", "http://127.0.0.1:" + port)
                            .contentType("application/json").content("{\"title\":\"API 로 고친 제목\",\"status\":\"CONFIRMED\"}"))
                    .andExpect(jsonPath("$.ok").value(true));
            assertEquals("API 로 고친 제목", items.find(id).title);
            assertNotNull(items.find(id).techStack, "보내지 않은 칸은 그대로 (예전에는 null 로 덮어써 500)");
            assertTrue(items.find(id).isConfirmed());
            mvc.perform(post("/api/assistant/ask").header("Origin", "http://127.0.0.1:" + port)
                            .contentType("application/json").content("{\"question\":\"이번 달 성과\"}"))
                    .andExpect(jsonPath("$.answer").isString()).andExpect(jsonPath("$.html").isString());
        }

        @Test
        void badApiRequestsAre400WithAMessage() throws Exception {
            mvc.perform(post("/api/assistant/ask").header("Origin", "http://127.0.0.1:" + port)
                            .contentType("application/json").content("{bad json"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isString());
            mvc.perform(post("/api/documents").header("Origin", "http://127.0.0.1:" + port)
                            .contentType("application/json").content("{\"from\":\"2026-99-99\"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", is("요청 형식이 올바르지 않습니다")));
            mvc.perform(post("/api/repos/9999/scan").header("Origin", "http://127.0.0.1:" + port))
                    .andExpect(jsonPath("$.error").isString());
        }

        @Test
        void analysisActions() throws Exception {
            mvc.perform(form("/analysis/retry-failed")).andExpect(status().is3xxRedirection());
            okFlash(form("/analysis/reanalyze-old"), "/settings", "다시 분석 대기");
        }
    }
}
