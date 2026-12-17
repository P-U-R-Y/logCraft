# 프롬프트 버전 관리

프롬프트는 이 프로그램의 결과물 품질을 정하는 핵심 로직이라 코드처럼 버전을 매기고, **버전이 바뀔 때마다 커밋 하나**로 남깁니다.

## 파일 구조

```
src/main/resources/prompts/
├── _common-rules.md        공통 규칙 (다른 프롬프트에 {{include:_common-rules}} 로 들어감)
├── commit-analysis.md      커밋 하나 분석 → 요약·유형·중요도·성과 문장 초안
├── work-grouping.md        커밋 → 작업 묶기
├── work-summary.md         작업 요약 + 보강 질문
├── document.md             문서 뼈대 ({{spec}}, {{focus}})
├── document-report.md …    기본 문서 종류별 지시 (document 버전에 포함)
├── document-custom.md      사용자 정의 문서 종류 ({{name}}, {{instruction}}, {{audience}})
├── document-audience-*.md  독자별 지시 (조직 안 / 회사 밖)
├── assistant.md            AI 비서
└── sanitize.md             내보내기 전 일반화
```

각 파일 첫 줄의 `<!-- version: N -->` 이 그 프롬프트의 버전입니다. 결과를 저장할 때 함께 기록됩니다.

| 프롬프트 | 버전이 기록되는 곳 | 버전이 바뀌면 |
|---|---|---|
| commit-analysis | 커밋 (`commit_log.prompt_version`) | 설정 화면에서 예전 버전 커밋만 골라 다시 분석할 수 있음 |
| work-summary | 작업 (`work_item.prompt_version`) | 작업에서 '다시 요약'을 누르면 새 버전 적용 |
| document | 문서 (`document.prompt_version`) | 다음에 만드는 문서부터 적용 |
| 그 밖 | 기록하지 않음 | 바로 적용 |

프롬프트마다 버전이 따로라서, 문서 프롬프트만 고쳤을 때 이미 분석한 커밋 수백 개를 다시 분석(= Claude 사용량 소모)하지 않아도 됩니다.

## 프롬프트를 고칠 때

1. `prompts/<이름>.md` 를 고치고 첫 줄의 version 을 1 올립니다.
   `_common-rules.md` 를 고쳤다면 그것을 포함하는 프롬프트(commit-analysis, work-grouping, work-summary, document, assistant)도 모두 올립니다. 입력은 프로그램이 `<<<입력 시작>>>`·`<<<입력 끝>>>` 으로 감싸 보내므로, 공통 규칙의 구분자 문구와 맞춰 둡니다.
2. `mvnw test` 를 실행하면 `PromptFingerprintTest` 가 새 지문을 알려 줍니다.
   ```
   commit-analysis: 새 버전의 지문을 기록하세요 -> commit-analysis=v2:1a2b3c4d5e6f7a8b
   ```
   이 줄을 `src/test/resources/prompt-fingerprints.properties` 에 반영합니다.
3. 프롬프트 변경만 담아 커밋하고 태그를 붙입니다.
   ```
   git commit -m "prompt(commit-analysis): v2 — 성능 개선 커밋의 전후 수치를 우선 추출" -m "배경: ... / 변경: ... / 기대 효과: ..."
   git tag prompt/commit-analysis/v2
   ```

내용만 바꾸고 버전을 그대로 두면 테스트가 실패합니다. 실수로 '같은 버전, 다른 결과'가 섞이는 것을 막기 위해서입니다.

## 커밋 메시지 규칙

```
prompt(<이름>): v<N> — 무엇을 바꿨는지 한 줄

배경: 어떤 결과가 아쉬웠는지 (예: 성능 커밋인데 resume_value 가 '하'로 나옴)
변경: 프롬프트에서 바꾼 규칙
확인: mock/실제 엔진으로 확인한 예시 (가능하면 전후 비교)
```

`git log --oneline -- src/main/resources/prompts` 로 프롬프트가 어떻게 다듬어졌는지 한눈에 볼 수 있습니다.
