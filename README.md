# 개발 이력 비서 (career-log-assistant)

> 커밋할 때마다 변경 내용을 LLM으로 분석해 쌓아 두고, 인사평가 실적·이력서·경력기술서·포트폴리오로 뽑아 주는 **내 PC 전용** 개발 이력 관리 도구

인사평가 시즌이나 이직 준비 때마다 "지난 반년 동안 무엇을 했지?"를 커밋 로그와 기억으로 다시 맞추는 일을 없애려고 만들었습니다.
커밋 순간의 맥락(메시지, 바뀐 코드)을 바로 분석해 두고, 사람에게는 **숫자와 배경처럼 코드에 없는 정보만** 묻습니다.

```mermaid
flowchart LR
    A[git commit] -->|post-commit 훅| B[로컬 서버<br/>127.0.0.1]
    B --> C[JGit 스캔<br/>본인 커밋만]
    C --> D[LLM 커밋 분석<br/>요약·이력서 가치·문장 초안]
    D --> E[작업 단위로 묶기<br/>+ 보강 질문]
    E --> F[문서 생성<br/>인사평가·이력서·경력기술서·포트폴리오]
    E --> G[정제 → 개인 private 저장소<br/>하루 1회 push]
```

## 주요 기능

| 기능 | 설명 |
| --- | --- |
| 자동 수집 | post-commit 훅 + 30분 주기 스캔. 모든 브랜치에서 등록한 이메일의 커밋만, 머지·lock 파일 커밋 제외 |
| 커밋 분석 | 요약, 유형(기능/성능/장애 대응…), 이력서 가치(상/중/하/대상 아님), `결과 + 무엇을 + 어떻게` 문장 초안 |
| 작업 묶기 | 이슈 키·범위·파일 근접성으로 커밋을 작업 단위로 묶고 문제/해결/결과/기술을 요약 |
| 보강 질문 | "개선 전후 수치가 있나요?"처럼 문장을 강하게 만들 정보만 모아서 질문, 답하면 다시 요약 |
| 문서 생성 | 목표 직무에 맞춰 강조점을 고르고, 문장마다 근거 작업(W번호)을 붙임. 수치를 지어내지 않음 |
| AI 비서 | 쌓인 기록만 근거로 대화형 질의 ("이번 반기 인사평가 초안 써줘") |
| 정제 내보내기 | 고객사명·도메인·이메일·IP·경로·식별자를 지운 Markdown만 개인 저장소로 push |
| 사용량 관리 | LLM 호출별 토큰·비용 기록, 하루 자동 분석 한도, 쉬는 시간, 한도 도달 시 자동 대기, 일시정지 |

## 설계에서 신경 쓴 점

- **원본은 PC 밖으로 나가지 않는다.** 서버는 127.0.0.1에만 열고, diff 원문은 저장하지 않으며, 외부로 나가는 것은 2단계(규칙 → LLM) 정제를 거친 Markdown뿐입니다. 다른 웹사이트가 로컬 서버를 조작하지 못하게 Host·Origin을 검사합니다.
- **LLM은 교체 가능한 부품.** 코드를 읽는 커밋 분석과 요약 텍스트만 다루는 작업의 엔진을 따로 고릅니다 (Claude Code 구독 / Anthropic API / 로컬 Ollama / mock). 코드를 외부로 보내면 안 되는 환경이면 커밋 분석만 로컬 모델에 맡길 수 있습니다.
- **엔진 문제와 데이터 문제를 구분.** 미로그인·사용량 한도는 커밋 '실패'로 세지 않고 대기로 둡니다. 설정을 고치면 그대로 이어서 분석합니다.
- **프롬프트도 버전 관리.** 프롬프트는 버전 붙은 파일이고, 내용을 바꾸고 버전을 올리지 않으면 테스트가 실패합니다. 결과마다 프롬프트 버전이 남아 필요한 것만 다시 분석합니다 → [docs/PROMPTS.md](docs/PROMPTS.md)
- **설치 없이.** 내장 DB(H2 + Flyway), 서버 렌더링 화면, 기본 Java(8)를 건드리지 않는 실행 스크립트.

자세한 구조와 결정 이유: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · 버전별 변경: [CHANGELOG.md](CHANGELOG.md)

## 기술 스택

Java 17 · Spring Boot 3.5 · MyBatis · H2 · Flyway · JGit · Thymeleaf · commonmark · JUnit 5 / Mockito
LLM: Claude Code CLI (`claude -p --output-format json`) · Anthropic Messages API · Ollama

## 시작하기 (Windows)

### 준비물

| 항목 | 확인 방법 |
| --- | --- |
| Java 17 이상 (기본 Java는 8이어도 됨) | `run.bat`이 IntelliJ 내장 Java나 설치된 JDK 중 17 이상을 찾아 씀 |
| Claude Code (로그인된 상태) | `claude -p "안녕"` 이 답하면 됨 |
| Git for Windows | `git --version` |
| 내보내기용 private 저장소 클론 (선택) | 예: `C:\career-log` |

### 실행

```bat
git clone <이 저장소> C:\tools\career-log-assistant
cd C:\tools\career-log-assistant
run.bat
```

처음 실행하면 빌드(1~3분) 후 브라우저에서 http://127.0.0.1:18080 이 열립니다. `git pull` 로 새 버전을 받은 뒤에도 `run.bat` 이 바뀐 것을 알아채고 다시 빌드합니다.
**검은 창을 닫으면 프로그램도 꺼집니다.** PC를 켤 때 자동 실행하려면 `Win + R` → `shell:startup` 에 `run.bat` 바로 가기를 넣으세요.

### 처음 할 일

1. **저장소** → 프로젝트들이 있는 상위 폴더를 넣고 '저장소 찾기' → 체크해서 등록 (훅 설치·스캔까지 한 번에). 본인 커밋 이메일은 git 설정에서 자동으로 제안·등록됩니다.
2. 과거 커밋이 많으면 저장소마다 **'이 날짜 이전은 건너뛰기'** 로 최근 몇 달만 분석합니다 (구독 사용량 절약).
3. **설정** → 'LLM 연결 테스트'. 내보낼 저장소 위치·시각, 엔진·모델, 목표 직무 목록도 여기서 바꿉니다.
4. **타임라인**에서 분석 결과 확인 → **작업** '모든 저장소 묶기' → **질문**에 아는 것만 답하기 → 확정.
5. **문서**에서 인사평가·이력서 등을 만들고, **AI 비서**에게 대화로 요청합니다.

### 커밋 메시지 형식 (결과 품질을 좌우)

diff로는 '무엇을'까지만 알 수 있어서, '왜'와 '결과'는 메시지에 있어야 합니다.

```
perf(주문조회): 목록 조회 쿼리에 복합 인덱스 추가

배경: 주문이 많은 날 목록 조회가 느림
영향: 조회 2.1초 → 0.4초 (모르면 비워 두기)
```

- 직접 커밋: `git config --global commit.template <설치 폴더>/docs/gitmessage.txt`
- Claude Code로 커밋: [docs/CLAUDE.md-snippet.md](docs/CLAUDE.md-snippet.md) 를 프로젝트의 CLAUDE.md에 추가

## 데이터와 보안

| 무엇 | 어디에 | 밖으로 나가는가 |
| --- | --- | --- |
| 커밋 메시지·분석 결과·작업·문서 | `%USERPROFILE%\.career-log-assistant\db` (H2 파일) | 아니요 |
| DB 백업 (매일 1개, 14개 보관) | `%USERPROFILE%\.career-log-assistant\backup` | 아니요 |
| 커밋 분석 때 diff | LLM 엔진에만 전달 (저장하지 않음) | 선택한 엔진으로만 |
| 정제한 Markdown | 내보내기 저장소의 `projects/`, `resume/`, `evaluation/` | 개인 private 저장소로 push |

- DB 폴더를 클라우드 동기화 폴더나 내보내기 저장소에 두지 마세요.
- API 키는 화면이나 DB에 두지 않고 환경 변수 `ANTHROPIC_API_KEY` 로만 받습니다.
- 내보내기를 끄거나 작업을 지우면, 이미 올린 파일도 다음 내보내기 때 저장소에서 지웁니다.
- DB를 SQL로 직접 보려면 `java -jar target/career-log-assistant.jar --spring.h2.console.enabled=true` 로 켠 뒤 `/h2-console` (기본은 꺼짐).

## LLM 엔진

| 엔진 | 설명 | 비용 |
| --- | --- | --- |
| `claude-cli` (기본) | 설치된 Claude Code를 `claude -p`로 호출, 로그인한 구독을 그대로 씀 | 구독 사용량에서 차감 |
| `anthropic` | Anthropic API 직접 호출 (`ANTHROPIC_API_KEY`) | API 사용량만큼 과금 |
| `ollama` | 로컬 Ollama. 코드가 PC 밖으로 나가지 않음 | 없음 (품질은 낮음) |
| `mock` | 가짜 응답. 화면과 흐름 확인용 | 없음 |

Claude 구독 한도(5시간·주간)는 Claude 채팅·Claude Code와 함께 씁니다. **사용량** 화면에서 하루 자동 분석 한도, 업무 시간 쉬기, 일시정지를 정할 수 있고, 직접 누르는 작업(문서·비서·지금 분석)은 한도에 세지 않습니다. 구독의 남은 사용량(%)은 Claude Code의 `/usage` 에서 확인합니다.

## 문제 해결

| 증상 | 확인할 것 |
| --- | --- |
| `Java 17 or later was not found` | JDK 21 zip을 `C:\tools`에 풀거나, JDK 폴더 경로를 `java-home.txt`에 한 줄로 적기 |
| `UnsupportedClassVersionError` | `java -jar`를 Java 8로 실행한 경우. `run.bat`으로 실행 |
| `Port 18080 was already in use` | 이미 켜져 있거나 다른 프로그램이 사용 중. `config/application.yml`에서 포트 변경 |
| `Database may be already in use` | 프로그램이 이미 켜져 있음. 하나만 실행 |
| 커밋이 안 모임 | 등록한 이메일이 `git log -1 --format=%ae` 와 같은지, 저장소 화면에서 '스캔' 메시지 확인 |
| `claude 명령을 실행하지 못했습니다` | PowerShell `where.exe claude` 결과를 설정 화면 'claude 경로'에 입력 |
| 내보내기 실패 | 내보내기 폴더에서 `git push` 가 직접 되는지 (Deploy key 등) |
| 다른 사이트에서 보낸 요청은 받지 않습니다 (403) | 주소창에 `127.0.0.1:18080` 으로 열었는지. 다른 도메인·포트로 연 경우 막힘 |

## 프로젝트 구조

```
src/main/java/dev/careerlog/
  config/   설정 (yml 기본값 + 화면에서 바꾼 값)
  git/      JGit 스캔, diff 잘라내기, 저장소 찾기, 훅 설치
  llm/      엔진(claude-cli / anthropic / ollama / mock), 라우터, 사용량 기록
  service/  스캔·분석·작업·문서·비서·정제·내보내기·백업·사용량 한도·백그라운드 작업
  mapper/   MyBatis 매퍼 (어노테이션)
  web/      화면별 컨트롤러 7개, JSON API, 로컬 전용 필터
src/main/resources/
  prompts/          버전 붙은 프롬프트
  db/migration/     Flyway 스키마
  templates/ static/ 화면
```

```bash
./mvnw test      # 단위 테스트 (프롬프트 버전 검사 포함)
./mvnw package   # target/career-log-assistant.jar
```
