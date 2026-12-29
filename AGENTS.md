# logCraft 작업 규칙

Claude Code 와 Codex 가 함께 읽는다. 코드를 보면 알 수 있는 것은 적지 않는다.
설계 결정과 이유는 `docs/ARCHITECTURE.md`, 프롬프트 관리는 `docs/PROMPTS.md` 에 있다. 관련된 곳을 고치기 전에 그 절을 읽는다.

## 확인하는 명령

Windows 는 `./mvnw` 대신 `mvnw.cmd`. Java 17 이상이 필요하다. PC 의 기본 Java 는 바꾸지 않는다.

- 테스트 하나: `./mvnw test -Dtest=UiRulesTest`
- 전체 (테스트·커버리지·정적 분석, CI 가 돌린다): `./mvnw verify -Pstatic-analysis`
- 브라우저 점검: `./mvnw package -DskipTests` 다음 `python scripts/e2e.py`

## 끝났다고 말하는 기준

- 바꾼 것에 맞는 확인이 통과한다. 전체 확인은 PR 의 CI(Windows·Ubuntu, 약 2분)가 하므로 PC 에서 되풀이하지 않는다.
  - 문서·규칙 파일만: 테스트를 돌리지 않는다. 링크와 적은 명령이 맞는지만 본다.
  - 코드: 고친 곳의 테스트와 `UiRulesTest`. DB·내보내기·커밋 처리를 고쳤으면 `DbLifecycleTest`, `DbRestoreTest`, `ExportFlowTest`, `KeepUserWorkTest` 도.
  - 화면·JS·CSS: 위에 더해 `WebFlowTest`. 브라우저 점검은 CI 에 맡긴다.
- 바꾼 것과 무관하게 이미 실패하던 테스트는 고치지 않고 보고에 적는다. main 에서도 실패하는지 한 번만 확인한다.
- 고친 버그에는 고치기 전에 실패하는 테스트가 있다.
- 사용자가 알아챌 변경이면 `CHANGELOG.md` 에 적고 `pom.xml` 버전을 올린다.
- 실행하지 않은 확인은 하지 않았다고 말한다.

## 코드만 봐서는 틀리기 쉬운 것

- `db/migration/` 에 이미 있는 파일은 고치지 않는다. 사용자 DB 가 열리지 않는다. 바꿀 것은 다음 번호의 새 파일로 만든다.
- 프롬프트를 고치면 첫 줄 버전과 `prompt-fingerprints.properties` 를 함께 바꾸고, 프롬프트만 따로 커밋한다.
- Thymeleaf 에서 `map[e]` 는 변수 e 가 아니라 "e" 라는 키를 찾는다. `map.get(e)` 로 쓴다.
- 화면 이름과 격자 규칙은 `UiRulesTest` 가 막는다. 테스트를 풀지 말고 화면을 고친다.
- H2 에서 `day` 같은 예약어를 열 이름으로 쓰지 않는다.
- 이 저장소는 공개다. 실제 회사·고객사·사람 이름, 내부 주소, 키를 코드·예시·커밋에 넣지 않는다.

## 커밋

`type(범위): 무엇을 했는지 한 줄` 뒤에 배경을 적는다. type 은 feat / fix / perf / refactor / chore / docs / test / prompt.
수치는 실제로 잰 것만 쓴다. main 에 바로 커밋하지 않고 브랜치에서 작업한다.

## Code Review Rules

동작이 틀리거나 데이터를 잃거나 비밀이 새는 문제만 지적한다. 형식·이름·취향은 지적하지 않는다. 문제가 없으면 없다고 답한다.
지적마다 파일과 줄, 어떤 입력에서 무엇이 잘못되는지, 안전한 고침을 적는다.

- **사용자가 쓴 내용 보존**: 확정한 작업, 질문의 답, 직접 고친 글은 스캔·재분석·합치기·업그레이드 뒤에도 남아야 한다.
- **밖으로 나가는 글**: AI 에 보내는 글은 `LlmRouter` 의 비밀값 가림을, 내보내기는 정제를 거쳐야 한다. 지나가지 못하면 보내지 않고 멈춰야 한다.
- **DB 변경**: 기존 마이그레이션은 그대로이고, 예전 DB 에 적용해도 데이터가 남아야 한다.
- **Windows**: 경로 구분자, 파일 잠금, 명령 인자의 따옴표 때문에 Windows 에서만 깨지지 않아야 한다.
