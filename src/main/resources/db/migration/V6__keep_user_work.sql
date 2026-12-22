-- 사용자가 직접 고치거나 표시를 바꾼 작업인지. 커밋이 rebase·squash 병합으로 사라져도 이런 작업은 지우지 않는다.
-- 지금까지는 기록하지 않아 구별할 수 없으므로, 이미 있는 작업은 모두 '손댄 것'으로 보고 지키는 쪽을 고른다
ALTER TABLE work_item ADD COLUMN user_edited BOOLEAN DEFAULT FALSE NOT NULL;
UPDATE work_item SET user_edited = TRUE;

-- 문서도 작업처럼 '내보내기 포함'을 표시한 것만 내보낸다 (새 문서는 꺼짐)
ALTER TABLE document ADD COLUMN exportable BOOLEAN DEFAULT FALSE NOT NULL;
-- 이미 내보내고 있던 문서(마지막 내보내기 때 종류·기간·언어마다 가장 최근 것)는 켜 둔다:
-- 끄면 다음 자동 내보내기가 내보내기 저장소의 파일을 말없이 지운다
UPDATE document d SET exportable = TRUE
 WHERE d.created_at <= (SELECT MAX(exported_at) FROM export_log WHERE status IN ('PUSHED', 'COMMITTED', 'NO_CHANGE'))
   AND NOT EXISTS (
       SELECT 1 FROM document n
        WHERE n.type = d.type AND n.lang = d.lang
          AND n.period_from IS NOT DISTINCT FROM d.period_from
          AND n.period_to IS NOT DISTINCT FROM d.period_to
          AND n.created_at <= (SELECT MAX(exported_at) FROM export_log WHERE status IN ('PUSHED', 'COMMITTED', 'NO_CHANGE'))
          AND (n.created_at > d.created_at OR (n.created_at = d.created_at AND n.id > d.id)));
