# logCraft 아키텍처

## 한눈에 보기

```mermaid
flowchart TB
    subgraph PC["내 PC (127.0.0.1 전용)"]
        Hook["post-commit 훅<br/>curl -m 2 (실패해도 커밋 영향 없음)"]
        subgraph App["Spring Boot 앱"]
            Filter["LocalOnlyFilter<br/>Host·Origin 검사, 보안 헤더"]
            Web["화면 컨트롤러 10개 + JSON API 3개<br/>(요청·화면만, Mapper 직접 사용 없음)"]
            Scan["ScanService<br/>JGit 스캔"]
            Analysis["AnalysisService<br/>1분마다 batch"]
            Work["WorkItem / Document / Assistant"]
            Export["Sanitizer → ExportService"]
            Jobs["JobService<br/>백그라운드 큐(단일 스레드)"]
            Usage["UsageService<br/>한도·일시정지"]
            Router["LlmRouter<br/>작업별 엔진 선택, 입력 구분, 사용량 기록"]
            Probe["EnvironmentProbe<br/>설치된 AI 도구 감지"]
        end
        DB[("H2 파일 DB<br/>~/.logcraft/db")]
        Repos["회사/개인 프로젝트 저장소들"]
        Out["내보내기 저장소 (선택)<br/>projects/ documents/"]
    end
    LLM["claude -p / codex exec / Anthropic API / Ollama"]
    GH["원격 git 저장소"]

    Hook --> Filter --> Web
    Web --> Scan --> Repos
    Scan --> DB
    Analysis --> Router --> LLM
    Probe -.->|첫 실행 자동 설정| Router
    Analysis --> Usage
    Work --> Router
    Jobs --> Work
    Jobs --> Export
    Export --> Out -->|git push| GH
    App --> DB
```

## 계층 규칙

| 계층 | 하는 일 | 하지 않는 일 |
| --- | --- | --- |
| `web` 컨트롤러 | 요청 값 받기, 서비스 호출, 결과 문구·화면 고르기 | DB(Mapper) 직접 사용, 검증 규칙 (생성자 의존성 6개 이하) |
| `web` 공통 | `GlobalModelAdvice`(데모·테마·LLM 오류), `PageExceptionHandler`(화면 오류), `ApiSupport`(JSON 오류), `Flash`(처리 후 알림) | |
| `service` | 규칙·검증·여러 Mapper 조합. `StatusService`(지금 상태 숫자), `SettingsService`(설정 규칙) 등 | 화면 문구 만들기 |
| `mapper` | SQL | 규칙 |

상태 값(`domain.Status`)과 설정 이름(`RuntimeConfig.Keys`)은 상수로만 쓴다. 화면 동작은 `WebFlowTest`(MockMvc)가 고정한다.

## 데이터 흐름

1. **수집** — 훅이 저장소 경로만 알리면 `ScanService` 가 JGit으로 로컬·원격 추적 브랜치를 모두 훑습니다. 등록한 이메일이 작성한 커밋만, 머지 커밋은 빼고, lock 파일 같은 제외 대상만 바꾼 커밋은 `SKIPPED` 로 저장합니다. 브랜치에서 사라진 커밋(amend·rebase)은 `SUPERSEDED` 로 바꾸고, 그 때문에 빈 작업은 지웁니다.
2. **커밋 분석** — 1분마다 `PENDING` 커밋을 batch 개씩 꺼내 커밋 메시지 + 변경 파일 목록 + 잘라낸 diff(파일당 3천 자, 전체 1만 2천 자)를 LLM에 보냅니다. 결과 JSON(요약·유형·중요도·문장 초안·보강할 정보)만 저장하고 diff 원문은 저장하지 않습니다.
3. **작업** — 분석이 끝난 커밋을 50개씩 LLM에 보내 작업 단위로 묶고, 작업마다 문제/해결/결과/기술과 보강 질문을 만듭니다. 사용자의 답은 다음 요약에 반영됩니다.
4. **문서·비서** — 작업 요약과 답변만 입력으로 씁니다(코드는 보내지 않음). 문서 종류는 기본 종류 + 사용자가 이름·작성 지시·독자(조직 안/회사 밖)로 정의한 종류이고, 회사 밖 독자용이면 고객사·내부 이름을 일반화하게 합니다. 문장마다 `(근거: W12)` 를 붙여 원본 작업으로 되짚을 수 있습니다.
5. **내보내기 (선택)** — 확정 + 내보내기 가능 작업과 종류·기간별 최신 문서를 규칙으로 정제하고 LLM으로 한 번 더 일반화한 뒤, 관리 폴더(`projects/`, `documents/`)만 커밋·push 합니다. 내보내기 위치를 정하지 않으면 아무것도 하지 않습니다.

## 커밋 상태

```mermaid
stateDiagram-v2
    [*] --> PENDING: 스캔
    [*] --> SKIPPED: 제외 파일만 변경
    PENDING --> DONE: 분석 성공
    PENDING --> FAILED: 응답 파싱 실패 등 (최대 3회 재시도)
    FAILED --> PENDING: 재시도 / '실패 다시 시도'
    PENDING --> PENDING: 엔진 없음·미로그인·사용량 한도 (실패로 세지 않음)
    PENDING --> SKIPPED: '이 날짜 이전 건너뛰기'
    SKIPPED --> PENDING: '건너뛴 것 되돌리기'
    DONE --> PENDING: commit-analysis 프롬프트 버전이 바뀐 뒤 재분석
    PENDING --> SUPERSEDED: amend·rebase 로 사라짐
    DONE --> SUPERSEDED
```

## 주요 결정

| 결정 | 이유 | 대안과 버린 이유 |
| --- | --- | --- |
| 내장 DB(H2 파일) + Flyway | 혼자 쓰는 도구라 설치 단계를 없애는 것이 가장 중요 | PostgreSQL: 성능 이점이 없고 설치·서비스 관리 부담 |
| JGit으로 직접 읽기 | git 설치 여부·버전·출력 형식에 영향을 받지 않음, 브랜치 판별을 코드로 제어 | `git log` 파싱: Windows 인코딩·경로 문제 |
| `claude -p` 를 빈 임시 폴더에서 stdin으로 호출 | 구독 로그인을 그대로 쓰면서, 분석 대상 저장소의 CLAUDE.md·설정이 섞이지 않게 함. 긴 프롬프트도 명령줄 길이 제한에 안 걸림 | API 키: 구독과 별도 과금 |
| 엔진 오류(`LlmUnavailableException`)와 한도(`LlmRateLimitException`)를 실패와 분리 | 설정만 고치면 이어서 분석되도록. 수백 개 커밋이 '실패'로 쌓이는 것 방지 | 모두 실패 처리: 재시도 횟수를 엉뚱하게 소모 |
| 커밋 분석 엔진과 작성 엔진 분리 | 코드를 외부로 보낼 수 없는 환경이면 코드를 읽는 단계만 로컬 모델로 | 엔진 하나: 보안 정책과 품질 중 하나를 포기 |
| 백그라운드 작업은 단일 스레드 큐 | 같은 구독 한도를 쓰는 LLM 호출이 몰리지 않게, 진행률 표시도 단순 | 병렬 실행: 한도에 더 빨리 걸림 |
| 프롬프트를 버전 붙은 파일 + 지문 테스트 | 결과마다 프롬프트 버전을 남겨, 바뀐 프롬프트의 결과만 다시 만들 수 있게 | 코드 상수 하나의 VERSION: 무관한 프롬프트 수정에도 전체 재분석 |
| 외부로 나가는 것은 정제한 Markdown만 | 회사 정보가 밖으로 새는 것이 가장 큰 위험 | DB 동기화: 원문이 그대로 나감 |
| 문서 종류를 코드가 아닌 데이터(템플릿)로 | 사람·팀마다 필요한 형식이 달라, 고정된 종류로는 대부분의 사용자를 만족시킬 수 없음 | 종류를 계속 추가: 프롬프트와 화면이 끝없이 늘어남 |
| 시작할 때 데이터 폴더를 정하고 예전 폴더를 옮김 (AppHome) | 이름을 바꿔도 기존 사용자의 기록이 끊기지 않게 | 새 폴더에서 새로 시작: 기록 유실 |
| Host·Origin 검사 필터 | 로그인이 없는 로컬 서버라 다른 웹사이트의 CSRF·DNS 리바인딩이 실제 위협 | Spring Security CSRF 토큰: 훅(curl)과 JSON API 처리가 번거로움 |
| 설정은 감지 → 추천 → 사람이 고침 | 사용자는 대부분 이미 쓰는 AI 도구가 있어, 경로·엔진 이름을 외워 넣게 할 이유가 없음. 저장한 설정이 있으면 덮어쓰지 않음 | 모두 직접 입력: 첫 실행 장벽 / 완전 자동: 용도(코드 반출 금지 등)를 반영 못 함 |
| CLI 실행은 `CliProcess` 하나로 | 시간 초과·프로세스 트리 종료·Windows `.cmd` 찾기를 엔진마다 따로 두지 않음 | 엔진별 구현: 같은 버그를 여러 번 고침 |
| LLM은 읽기 전용으로 격리 | 분석 대상 커밋에 악의적인 지시문이 있어도 파일 수정·명령 실행·외부 도구 호출로 이어지지 않게 | 프롬프트로만 금지: 모델이 따르지 않으면 막을 방법이 없음 |
| 입력은 `InputFrame` 으로 감싸고 비밀값은 `SecretRedactor` 로 가림 | 입력과 지시를 구분해 프롬프트 인젝션을 줄이고, 키·토큰이 외부 LLM으로 나가지 않게 | 그대로 전달: 커밋에 섞인 비밀값이 그대로 나감 |
| 오류는 '예상한 것'과 '예상 못 한 것'으로 나눔 (`UserMessages`) | 입력 오류는 고칠 방법을 바로 보여 주고, 내부 오류는 스택·SQL 대신 오류 번호만 보여 줘 정보 노출을 막음 | 예외 메시지 그대로 표시: 내부 구조 노출, 사용자는 뜻을 모름 |
| 색은 디자인 토큰 + `light-dark()`, 테마는 `<html data-theme>` 의 `color-scheme` 으로 | 색 정의가 한 곳이라 테마를 더해도 규칙이 두 벌로 갈라지지 않고, 날짜 입력 같은 기본 컨트롤도 함께 바뀜. 테마는 서버 설정이라 첫 화면부터 깜빡임 없음 | 다크용 CSS 를 따로 두기: 값이 두 곳에서 어긋남 / localStorage 저장: 그리기 전 인라인 스크립트가 필요한데 CSP 로 막음 |
| 다국어는 '문서 작성 언어'부터, 화면 다국어는 보류 | 이 도구에서 언어가 실제로 필요한 곳은 결과물(문서). 기록은 한 언어로 쌓고 문서만 고른 언어로 쓰면 근거가 하나로 유지됨. 화면 문구는 약 1,100곳(화면·서버 메시지·스크립트)이라, 쓰는 사람이 늘 때 메시지 파일(`messages_*.properties` + `#{}`)로 한 번에 옮기는 편이 안전 | 화면 일부만 번역: 언어가 섞인 화면 / 기록 자체를 다국어로: 같은 일을 언어마다 따로 관리 |

## 데이터 폴더 보호

`AppHome.init()` 이 DB 를 열기 전에 `DataFolderGuard.protect()` 를 부른다. 결과(`Report`)는 `DataFolderService` 가 화면 문구로 바꾼다.

| 결정 | 이유 | 고르지 않은 것 |
| --- | --- | --- |
| Windows 권한은 `icacls /save` 의 SDDL 로 읽는다 | SID 로 적혀 Windows 언어와 상관없다 (Java ACL API 는 계정 이름이 언어마다 달라 비교할 수 없음) | PowerShell `Get-Acl`: 느리고 회사 PC 정책으로 막힐 수 있음 |
| 다른 대상이 있을 때만 바꾼다 | 기본 위치(사용자 폴더)는 원래 본인만 열 수 있어 손대지 않고, 회사 관리 도구(SYSTEM·Administrators)는 남긴다 | 실행할 때마다 덮어쓰기: 사용자가 일부러 바꾼 권한까지 지움 |
| 본인 권한을 먼저 준 뒤 상속을 끊는다 | 중간에 실패해도 본인이 잠기지 않는다 | 상속부터 끊기 |
| 동기화 폴더는 알리기만 한다 | 옮기면 다른 프로그램(동기화 앱)과 경로가 엉킬 수 있어 사용자가 정한다 | 자동으로 옮기기 |

## 검증 단계

| 단계 | 도구 | 무엇을 지키나 |
| --- | --- | --- |
| 단위 | JUnit | 정제·비밀값 가림·입력 구분·설정 검증 같은 규칙 |
| 화면 흐름 | MockMvc (`WebFlowTest`) | 모든 화면·저장 흐름·JSON API·보안 검사. 구조를 바꿀 때 안전망 |
| 내보내기 흐름 | 실제 git: 원격(bare)·이 PC·다른 PC clone (`ExportFlowTest`) | 처음 올리기·변경 없음·바뀐 것만·push 끔/다시 켬·다른 곳의 커밋 합치기·충돌 되돌리기·지우기·멈추는 조건·미리보기 |
| DB 수명 | Flyway + H2 (`DbLifecycleTest`) | 예전 버전 DB 에 새 마이그레이션을 적용해도 데이터 유지, 백업 zip 을 풀어 다시 열기 |
| 플랫폼 | CI Windows·Ubuntu | 경로·명령 찾기·권한(icacls) 같은 OS 차이 |
| 브라우저 | Playwright (`scripts/e2e.py`) | 실제 jar 를 데모 모드로 띄워 JS·화면·내보내기 push 까지 |
| 커버리지 | JaCoCo | 기준선 아래로 떨어지는 변경을 막음 |

## 실패할 때 멈추는 곳 (fail-closed)

조용히 넘어가면 데이터가 밖으로 새거나 되돌릴 수 없게 되는 곳은, 계속하지 않고 멈춘 뒤 이유를 보여 준다.

| 곳 | 멈추는 조건 | 이유 |
| --- | --- | --- |
| 내보내기 정제 (`Sanitizer`) | 정제 규칙 하나라도 적용 실패 | 건너뛰면 지우려던 말이 원격 저장소에 그대로 올라간다. 저장할 때도 찾을 말·바꿀 말을 모두 검사(`Sanitizer.problem`) |
| DB 열기 전 (`H2VersionGuard`) | H2 버전이 바뀌었는데 원본을 복사하지 못함 | H2 는 버전 간 파일 호환을 보장하지 않는다. 복사본 없이 열면 되돌릴 방법이 없다 |
| DB 열기 (`H2VersionFailureAnalyzer`) | 파일 형식 때문에 열지 못함 | 긴 스택 대신 원인·복사본 위치·되돌리는 방법을 보여 준다 |

H2 버전은 pom 의 `h2.version` 으로 고정하고 Dependabot 에서도 뺐다. 값이 바뀌면 `H2VersionGuardTest` 가 실패한다.
올릴 때는 예전 버전으로 `SCRIPT TO` → 새 버전으로 `RUNSCRIPT FROM` 하는 옮기기 절차를 함께 만든다.

로그는 콘솔과 함께 데이터 폴더의 `logs/logcraft.log` 에 남긴다 (날짜별, 7일·100MB). 화면의 오류 번호로 찾는다.

## 테이블

| 테이블 | 내용 |
| --- | --- |
| `repository` | 등록한 저장소, 외부용 이름, 고객사명, 백필 시작일, 훅 설치 여부 |
| `author_identity` | 본인 커밋 이메일 |
| `commit_log` | 커밋 메타데이터와 분석 결과, 상태, 프롬프트 버전, 작업 ID |
| `work_item` / `work_item_note` | 작업 요약 / 보강 질문과 답·메모 |
| `document` / `document_source` | 생성 문서(종류 이름·강조 관점 포함) / 근거 작업 |
| `doc_template` | 사용자가 정의한 문서 종류 (이름, 작성 지시, 독자) |
| `llm_usage` | LLM 호출별 작업·엔진·모델·토큰·비용·시간·성공 여부 |
| `app_setting` | 화면에서 바꾼 설정, 한도, 일시정지 상태 |
| `mask_rule`, `export_log`, `assistant_message` | 정제 규칙, 내보내기 이력, 비서 대화 |

## 알려진 한계

- **혼자, 한 PC에서** 쓰는 것을 전제로 합니다. 로그인이 없으므로 PC에 접근할 수 있는 사람은 화면을 열 수 있습니다. DB 파일은 한 번에 한 프로세스만 엽니다.
- 분석 품질은 커밋 메시지에 크게 의존합니다. diff는 길이 제한으로 잘리며, 큰 커밋일수록 '무엇을'이 흐려집니다.
- 다른 사람이 squash-merge 한 커밋처럼 작성자 이메일이 바뀐 커밋은 그 이메일을 등록해야 모입니다.
- 사용량 한도 감지는 Claude Code가 돌려주는 오류 문구에 기대므로, 문구가 바뀌면 일반 실패로 처리될 수 있습니다.
- 정제는 규칙 + LLM 방식이라 완벽하지 않습니다. 처음 몇 번은 '미리보기'로 확인하고, 사내 용어는 정제 규칙에 추가하세요.
- 자동 분석(스케줄러)과 백그라운드 작업은 서로 다른 스레드라, 드물게 LLM 호출이 동시에 두 개 나갈 수 있습니다.
- 문서 생성 입력에 작업 수 제한이 없어, 기간을 아주 길게 잡으면 프롬프트가 커집니다.
