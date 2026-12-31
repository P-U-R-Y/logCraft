-- 지금까지 걸러 온 커밋 가운데 놓쳤을 만한 것을 다시 분석한다 (최근 1년. 자동 분석의 하루 한도 안에서 차례로 한다)
-- 1) jar·lock 같은 제외 파일만 바뀌어 보지 않은 것. '이 날짜 이전 건너뛰기'로 직접 뺀 것과 바뀐 파일이 없는 것은 그대로 둔다
UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0
 WHERE summary_status = 'SKIPPED' AND error_message IS NULL AND files <> '[]'
   AND committed_at >= DATEADD(YEAR, -1, CURRENT_TIMESTAMP);
-- 2) 버전만 올린 것으로 보고 '대상 아님'이라 한 보안 취약점 조치
UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0
 WHERE summary_status = 'DONE' AND resume_value = '대상 아님' AND work_item_id IS NULL
   AND (UPPER(message) LIKE '%CVE-%' OR message LIKE '%취약점%' OR UPPER(message) LIKE '%VULNERABILIT%')
   AND committed_at >= DATEADD(YEAR, -1, CURRENT_TIMESTAMP);
