-- 문서를 쓴 언어 (ko / en / ja). 기록과 분석은 한국어로 두고, 문서만 고른 언어로 쓴다
ALTER TABLE document ADD COLUMN lang VARCHAR(10) DEFAULT 'ko' NOT NULL;
