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
}
