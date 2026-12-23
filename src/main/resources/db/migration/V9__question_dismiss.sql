-- 모르는 질문은 '모름'으로 끝낼 수 있게. 지우지 않고 남겨 두어야 다시 요약할 때 같은 질문을 또 하지 않는다
ALTER TABLE work_item_note ADD COLUMN dismissed_at TIMESTAMP WITH TIME ZONE;
