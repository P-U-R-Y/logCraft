# logCraft 아키텍처

## 한눈에 보기

```mermaid
flowchart TB
    subgraph PC["내 PC (127.0.0.1 전용)"]
        Hook["post-commit 훅<br/>curl -m 2 (실패해도 커밋 영향 없음)"]
        subgraph App["Spring Boot 앱"]
            Filter["LocalOnlyFilter<br/>Host·Origin 검사"]
            Web["화면 컨트롤러 7개 + JSON API"]
            Scan["ScanService<br/>JGit 스캔"]
            Analysis["AnalysisService<br/>1분마다 batch"]
            Work["WorkItem / Document / Assistant"]
            Export["Sanitizer → ExportService"]
            Jobs["JobService<br/>백그라운드 큐(단일 스레드)"]
            Usage["UsageService<br/>한도·일시정지"]
            Router["LlmRouter<br/>작업별 엔진 선택 + 사용량 기록"]
        end
        DB[("H2 파일 DB<br/>~/.logcraft/db")]
        Repos["회사/개인 프로젝트 저장소들"]
        Out["내보내기 저장소 (선택)<br/>projects/ documents/"]
    end
    LLM["claude -p / Anthropic API / Ollama"]
    GH["원격 git 저장소"]

    Hook --> Filter --> Web
    Web --> Scan --> Repos
    Scan --> DB
    Analysis --> Router --> LLM
    Analysis --> Usage
    Work --> Router
    Jobs --> Work
    Jobs --> Export
    Export --> Out -->|git push| GH
    App --> DB
```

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
