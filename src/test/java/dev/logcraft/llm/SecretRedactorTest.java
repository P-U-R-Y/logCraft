package dev.logcraft.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SecretRedactorTest {

    private static void hidden(String input, String secret) {
        String out = SecretRedactor.redact(input);
        assertFalse(out.contains(secret), "가려야 함: " + out);
        assertTrue(out.contains(SecretRedactor.MASK), out);
    }

    @Test
    void hidesCommonSecrets() {
        hidden("aws_key = AKIAIOSFODNN7EXAMPLE", "AKIAIOSFODNN7EXAMPLE");
        hidden("token: ghp_abcdefghijklmnopqrstuvwxyz0123456789", "ghp_abcdefghijklmnopqrstuvwxyz0123456789");
        hidden("ANTHROPIC=sk-ant-api03-abcdefghijklmnopqrstuvwxyz", "sk-ant-api03-abcdefghijklmnopqrstuvwxyz");
        hidden("spring.datasource.password=Sup3rS3cret!", "Sup3rS3cret!");
        hidden("\"apiKey\": \"live_1234567890abcdef\"", "live_1234567890abcdef");
        hidden("url: jdbc:postgresql://admin:hunter22@db.internal:5432/shop", "hunter22");
        hidden("-----BEGIN RSA PRIVATE KEY-----\nMIIEow\n-----END RSA PRIVATE KEY-----", "MIIEow");
        hidden("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop", "eyJhbGciOiJIUzI1NiJ9");
    }

    @Test
    void keepsOrdinaryCode() {
        String code = "password: ${DB_PASSWORD}\nboolean tokenExpired = isExpired(t);\nint timeout = 30;";
        assertEquals(code, SecretRedactor.redact(code), "설정 참조와 평범한 코드는 그대로");
    }

    @Test
    void countsOnlyTheMasksAddedThisTime() {
        String before = "token = \"ghp_abcdefghijklmnopqrstuvwxyz0123456789\"\npassword: s3cretValue1\n이미 " + SecretRedactor.MASK;
        String after = SecretRedactor.redact(before);
        org.junit.jupiter.api.Assertions.assertEquals(2, SecretRedactor.count(after) - SecretRedactor.count(before));
        org.junit.jupiter.api.Assertions.assertEquals(0, SecretRedactor.count(null));
    }

    private static void kept(String text) {
        assertEquals(text, SecretRedactor.redact(text));
    }

    /** diff 안의 한 줄로 만든다 (파일 이름에 따라 규칙이 달라진다) */
    private static String diff(String file, String line) {
        return "diff --git a/" + file + " b/" + file + "\nindex 1..2 100644\n--- a/" + file + "\n+++ b/" + file + "\n@@ -1 +1 @@\n" + line + "\n";
    }

    @Test
    void hidesPlainWordsInConfigFiles() {
        hidden(diff("src/main/resources/application.properties", "+spring.datasource.password=qwertyuiop"), "qwertyuiop");
        hidden(diff("config/application-dev.yml", "+    password: correcthorse"), "correcthorse");
        hidden(diff("application.yml", "+    password: 1234"), "1234");
        hidden(diff("application.yml", "-    password: \"old,pass;word#1\""), "word#1");      // 지운 줄도, 특수 문자 뒤까지
        hidden(diff("app.properties", "+db.password=ab,cd;ef#12"), "ef#12");
        hidden(diff("docker-compose.yml", "+      - MYSQL_ROOT_PASSWORD=rootroot"), "rootroot");
        hidden(diff("deploy/.env.sample", "+export API_KEY=abcdefgh"), "abcdefgh");
    }

    @Test
    void keepsCodeAndSettingsThatAreNotSecrets() {
        kept(diff("src/A.java", "+    String password = userPassword;\n+    token = request.getToken();\n+    this.secret = secret;\n+    int tokenCount = 1024;"));
        kept(diff("a.ts", "+  password: string;\n+  const token = await getToken('Authorization');\n+  fields = ['password', 'email'];"));
        kept(diff("a.py", "+    connect(password=pwd, token=token)"));
        kept(diff("application.yml", "+  token-type: bearer\n+  password-encoder: bcrypt\n+  token-validity-in-seconds: 86400000\n+  max-tokens: 4096\n"
                + "+  password: ${DB_PASSWORD}\n+  secret: \"{{ .Values.secret }}\"\n+  password: # 환경 변수로\n+  id-token: write"));
        kept(diff("ci.yml", "+          persist-credentials: false # 토큰을 남기지 않게"));
        kept("<password>${db.password}</password> <property name=\"password\" value=\"${pw}\"/>");
        kept("Bearer 인증으로 바꾸고 basic authentication 은 뺐다. WHERE password = #{password}");
        kept("비밀번호: BCrypt 로 저장, 토큰 만료 30분, password 검증 추가, docker run -v \"$PWD\":/repo");
        kept("주문 2026-1201-0001-0002 와 20261201-1234567, 버전 1.12.2-1234567");
    }

    @Test
    void hidesOtherShapes() {
        hidden("<password>Abc12345!</password>", "Abc12345!");
        hidden("<property name=\"password\" value=\"Abc12345!\"/>", "Abc12345!");
        hidden("ALTER USER app IDENTIFIED BY 'Abc12345!'", "Abc12345!");
        hidden("CREATE USER app WITH PASSWORD 'Abc12345!'", "Abc12345!");
        hidden("Authorization: Bearer 9f8e7d6c5b4a39281706", "9f8e7d6c5b4a39281706");
        hidden("curl -H 'Authorization: Basic dXNlcjpwYXNzd29yZA=='", "dXNlcjpwYXNzd29yZA");
        hidden(diff("A.java", "+ds.setPassword(\"Abc12345!\");"), "Abc12345!");
        hidden(diff("A.java", "+props.put(\"db.password\", \"Abc12345!\");"), "Abc12345!");
        hidden("glpat-abcdefghij1234567890", "glpat-abcdefghij1234567890");
        hidden("https://hooks.slack.com/services/T000/B000/XXXXXXXX", "B000");
        hidden("임시 비밀번호: Abc12345!", "Abc12345!");
        hidden("접속은 password=qwertyuiop 로", "qwertyuiop");
        hidden("담당자 010-1234-5678", "1234-5678");
        hidden("테스트 카드 4111-1111-1111-1111", "4111-1111");
        hidden("주민번호 900101-1234567", "1234567");
    }

    @Test
    void redactingTwiceChangesNothing() {
        String once = SecretRedactor.redact(diff("a.yml", "+  password: hunter22") + "token: ghp_abcdefghijklmnopqrstuvwxyz0123456789\n<password>Abc12345!</password> Bearer 9f8e7d6c5b4a39281706");
        assertEquals(once, SecretRedactor.redact(once));
    }

    /** 공백 없는 긴 글(최소화한 파일, base64)에서 멈추지 않는다 */
    @Test
    void staysFastOnLongUnbrokenText() {
        for (String unit : new String[]{"a", "a.", "token", "password=", "\"token\",", "<token>", "1234-"}) {
            String s = unit.repeat(200_000 / unit.length());
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> SecretRedactor.redact(s), unit);
        }
    }
}
