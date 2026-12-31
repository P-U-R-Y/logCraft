-- 라이브러리 파일(jar)을 바꿨는데 '대상 아님'이라 보고서에 들어갈 수 없던 커밋을 살린다 (최근 1년).
-- 분석은 이미 되어 있으므로 다시 하지 않고 중요도만 고친다. 다음 자동 묶기에서 작업이 된다
UPDATE commit_log SET resume_value = '하'
 WHERE summary_status = 'DONE' AND resume_value = '대상 아님' AND work_item_id IS NULL
   AND LOWER(files) LIKE '%.jar"%' AND LOWER(files) NOT LIKE '%-wrapper.jar"%'
   AND committed_at >= DATEADD(YEAR, -1, CURRENT_TIMESTAMP);
