# logCraft

> 커밋에서 업무 기록을 만드는 로컬 도구. 커밋할 때마다 바뀐 내용을 LLM으로 분석해 작업 단위로 정리하고, 필요할 때 요약·보고·회고 같은 문서로 만들어 줍니다.

"지난달에 뭘 했더라?"를 커밋 로그를 뒤져 가며 다시 맞추지 않도록, **커밋하는 순간의 맥락**(메시지와 바뀐 코드)을 바로 정리해 둡니다.
사람에게는 코드에 없는 정보(수치, 배경)만 짧게 묻습니다. 모든 기록은 내 PC 안에만 저장됩니다.

![logCraft 화면 흐름: AI 비서 → 타임라인 → 작업 → 보강 질문 → 문서](docs/images/flow.gif)

<sub>데모 모드 화면입니다. 가상의 예시 저장소로 만든 데이터이며, 직접 실행해 볼 수 있습니다 → [데모로 둘러보기](#데모로-둘러보기)</sub>

```mermaid
flowchart LR
    A[git commit] -->|post-commit 훅| B[logCraft<br/>127.0.0.1]
    B --> C[본인 커밋 수집]
    C --> D[커밋 분석<br/>요약·중요도·성과 문장]
    D --> E[작업 단위로 묶기<br/>+ 보강 질문]
    E --> F[문서 생성<br/>보고·성과·회고·직접 정의]
    E --> G[AI 비서<br/>대화로 질의]
    E -.->|선택| H[정제 후 별도 git 저장소로 내보내기]
```

## 기능

| 기능 | 설명 |
| --- | --- |
| 자동 수집 | post-commit 훅 + 주기 스캔. 모든 브랜치에서 내 이메일로 작성한 커밋만, 머지·lock 파일 커밋은 제외 |
| 커밋 분석 | 요약, 유형(기능·성능·장애 대응…), 중요도, `결과 + 무엇을 + 어떻게` 한 문장 초안 |
| 작업 묶기 | 이슈 키·범위·파일 근접성으로 커밋을 작업으로 묶고 문제 / 해결 / 결과 / 기술을 요약 |
| 보강 질문 | 기록을 구체적으로 만들 정보(전후 수치, 배경)만 모아서 질문, 답하면 다시 요약 |
| 문서 | 기본 종류(기간 업무 보고, 성과 정리, 프로젝트 회고, 경력 기술, 이력서 항목) + **직접 정의한 종류**. 강조할 관점을 자유롭게 적고, 문장마다 근거 작업(W번호)이 붙음. **한국어·English·日本語** 중 골라 작성 |
| AI 비서 | 쌓인 기록만 근거로 대화형 질의. 자주 쓰는 질문은 버튼으로 저장 |
| 사용량 관리 | LLM 호출별 토큰·비용 기록, 하루 자동 분석 한도, 쉬는 시간, 한도 도달 시 대기, 일시정지 |
| 내보내기 (선택) | 고객사명·도메인·이메일·IP·경로·식별자를 지운 Markdown을 별도 git 저장소에 커밋 |

### 내 용도에 맞게 바꿀 수 있는 것

| 무엇을 | 어디서 |
| --- | --- |
| 만들 문서 형식 (예: 주간 보고, 분기 회고, 인수인계 메모) | 문서 → 문서 종류 추가 |
| 문서에서 강조할 관점 (예: 성능 개선, 협업) | 문서를 만들 때 입력 / 설정에서 자주 쓰는 관점 등록 |
| AI 비서 빠른 질문 버튼 | 설정 → 고급 설정 |
| LLM 엔진·모델, 분석 속도, 하루 한도, 쉬는 시간 | 설정 / 사용량 |
| 내보내기 위치·시각·정제 규칙 | 설정 |
| 문서 작성 언어 | 문서를 만들 때 선택 (기록은 한국어 그대로). 만든 문서는 문서 화면에서 '…로 옮기기' |
| 화면 테마 (시스템·밝게·어둡게) | 위쪽 메뉴 오른쪽의 세 버튼 |

처음부터 모두 채울 필요는 없습니다. **설치된 AI 도구를 찾아 알맞게 맞춰 두고, 사람은 고칠 것만 고치는** 방식입니다.

| 직접 찾아 적던 것 | 지금은 |
| --- | --- |
| LLM 엔진·실행 파일 경로 | 첫 실행 때 Claude Code → Codex → API 키 → Ollama 순으로 찾아 자동 설정. 설정의 'AI 연결'에서 다른 도구로 한 번에 바꾸기 |
| 문서 종류의 작성 지시 | 원하는 문서를 한 줄로 적으면 AI가 이름·지시·독자 초안을 채움 |
| 정제(가림) 규칙 | 최근 기록에서 AI가 밖에 나가면 안 될 이름을 찾아 후보로 보여 줌. 고른 것만 추가 |
| 커밋 이메일 | 등록한 저장소의 커밋에서 찾아 추천 |

## 데모로 둘러보기

내 저장소를 등록하거나 LLM 을 연결하지 않고, 전체 흐름이 채워진 상태를 바로 볼 수 있습니다.

```bash
run.bat --demo      # Windows
./run.sh --demo     # macOS / Linux
```

http://127.0.0.1:18081 에서 가상의 '쇼핑몰 주문 API' 저장소(커밋 14개)로 수집 → 분석 → 작업 묶기 → 보강 질문 → 문서 → AI 비서까지 만들어진 화면이 열립니다.

- LLM 대신 미리 써 둔 결과를 돌려주는 데모 엔진을 쓰고, 그 밖의 처리는 실제 코드 그대로입니다.
- 데이터는 `~/.logcraft-demo` 에 따로 저장되어 실제 기록(`~/.logcraft`)과 섞이지 않고, 실행할 때마다 처음 상태로 돌아갑니다.
- 데모에서도 버튼은 모두 동작합니다. 문서 종류를 추가하거나 질문에 답해 보세요.

### 화면

| | |
| --- | --- |
| ![AI 비서](docs/images/01-assistant.png) <br> **AI 비서** — 쌓인 기록만 근거로 대화형 정리 | ![타임라인](docs/images/02-timeline.png) <br> **타임라인** — 커밋마다 요약·중요도·성과 문장 초안 |
| ![작업](docs/images/03-work-item.png) <br> **작업** — 커밋을 묶어 문제 / 해결 / 결과로 요약 | ![보강 질문](docs/images/04-questions.png) <br> **보강 질문** — 코드에 없는 수치·배경만 질문 |
| ![문서](docs/images/05-document.png) <br> **문서** — 문장마다 근거 작업(W번호) 표시 | ![문서 종류](docs/images/06-documents.png) <br> **문서 종류** — 필요한 형식을 직접 정의 |

## 시작하기

### 준비물

- **Java 17 이상** — Windows의 `run.bat` 은 기본 Java가 8이어도 PC에서 17 이상을 찾아 씁니다
- **Git**
- **LLM 하나** — 로그인된 [Claude Code](https://docs.claude.com/en/docs/claude-code/overview) 또는 [Codex CLI](https://github.com/openai/codex), Anthropic API 키, 로컬 Ollama 중 하나. 무엇이 있는지는 logCraft가 찾습니다

### 실행

```bash
git clone https://github.com/<owner>/logCraft.git
cd logCraft
run.bat        # Windows
./run.sh       # macOS / Linux
```

처음 실행하면 빌드(1~3분) 후 http://127.0.0.1:18080 에서 열립니다. 새 버전을 `git pull` 한 뒤에도 스크립트가 알아채고 다시 빌드합니다.

### 처음 할 일

첫 화면의 **시작하기** 순서를 따라가면 됩니다.

1. **저장소** — 프로젝트들이 있는 상위 폴더를 넣고 '저장소 찾기' → 체크해서 등록 (훅 설치·스캔까지 한 번에, 커밋 이메일도 자동으로 찾음)
2. **설정 → AI 연결** — 자동으로 고른 도구가 맞는지 보고 '연결 테스트' (다른 도구를 쓰려면 표에서 '이걸로 쓰기')
3. 과거 커밋이 많으면 저장소마다 **'이 날짜 이전은 건너뛰기'** 로 최근 기간만 분석
4. **타임라인** 확인 → **작업** '모든 저장소 묶기' → **질문**에 아는 것만 답하기
5. **문서**에서 원하는 형식으로 만들거나, **AI 비서**에게 대화로 요청

### 커밋 메시지 (결과 품질을 좌우합니다)

코드만으로는 '무엇을'까지만 알 수 있습니다. '왜'와 '결과'를 메시지에 적어 두면 기록이 훨씬 구체적이 됩니다.

```
perf(주문조회): 목록 조회 쿼리에 복합 인덱스 추가

배경: 주문이 많은 날 목록 조회가 느림
영향: 조회 2.1초 → 0.4초 (모르면 비워 두기)
```

- 템플릿: `git config --global commit.template <logCraft 폴더>/docs/gitmessage.txt`
- Claude Code로 커밋한다면 [docs/CLAUDE.md-snippet.md](docs/CLAUDE.md-snippet.md) 를 프로젝트의 CLAUDE.md에 추가

## 데이터와 보안

| 무엇 | 어디에 | 밖으로 나가는가 |
| --- | --- | --- |
| 커밋 메시지·분석 결과·작업·문서 | `~/.logcraft/db` (H2 파일 하나) | 아니요 |
| DB 백업 (매일 1개, 14개 보관) | `~/.logcraft/backup` | 아니요 |
| 분석할 때의 diff | 선택한 LLM 엔진에만 전달, 저장하지 않음 | 엔진으로만 |
| 정제한 Markdown | 내보내기 저장소 `projects/`, `documents/` | 내보내기를 켠 경우에만 |

- 서버는 `127.0.0.1` 에만 열리고, 다른 웹사이트가 보내는 요청(CSRF·DNS 리바인딩)은 막습니다. 화면에는 CSP 등 브라우저 보안 헤더를 붙입니다.
- **LLM에는 읽기만 허락합니다.** Claude Code는 도구·MCP·세션 저장을 끈 채로, Codex는 읽기 전용 샌드박스·임시 세션으로 실행합니다. 커밋 내용에 섞인 지시문은 따르지 않도록 입력을 구분해 넘깁니다.
- **비밀값은 LLM에 보내기 전에 가립니다.** diff·메시지 속 API 키·토큰·비밀번호 형태의 값을 지우고, `.env`·`*.pem`·`*.key`·`id_rsa*`·`*.tfstate` 같은 파일은 diff에서 아예 뺍니다.
- 오류 화면에는 내부 정보 대신 오류 번호만 보여 주고, 같은 번호로 로그를 남깁니다.
- API 키는 화면이나 DB에 두지 않고 환경 변수 `ANTHROPIC_API_KEY` 로만 받습니다.
- 내보내기를 끄거나 작업·문서를 지우면, 이미 내보낸 파일도 다음 내보내기 때 지웁니다.
- **원본 DB가 있는 데이터 폴더는 본인만 열 수 있게 합니다.** 실행할 때마다 권한을 확인해, 이 PC의 다른 사용자·그룹(Users, Authenticated Users 등)에게 열려 있으면 본인·SYSTEM·Administrators 만 남깁니다(Windows는 icacls, macOS·Linux는 700). 기본 위치(사용자 폴더 안)는 원래 본인만 열 수 있어 바꾸지 않습니다. 확인만 하려면 `--logcraft.protect-data=false`.
- 데이터 폴더가 OneDrive·Dropbox·iCloud·Google Drive·Box 동기화 폴더 안이면 모든 화면 위쪽에 알립니다. 상태는 **설정 → 데이터 폴더**에서 봅니다.
- 데이터 폴더를 옮기려면 프로그램을 끄고 폴더를 옮긴 뒤 `run.bat --logcraft.home=<폴더>` 로 실행합니다(`java -Dlogcraft.home=<폴더> -jar …` 도 됩니다). DB를 SQL로 보려면 `--spring.h2.console.enabled=true` (기본은 꺼짐).

## LLM 엔진

코드를 읽는 **커밋 분석**과, 요약 텍스트만 다루는 **나머지 작업**(묶기·요약·문서·비서·정제)의 엔진을 따로 고를 수 있습니다.

| 엔진 | 설명 |
| --- | --- |
| `claude-cli` | 설치된 Claude Code를 `claude -p` 로 호출. 로그인한 계정의 사용량을 씀 |
| `codex-cli` | 설치된 Codex CLI를 `codex exec` 로 호출. 로그인한 계정의 사용량을 씀 |
| `anthropic` | Anthropic API (`ANTHROPIC_API_KEY`) |
| `ollama` | 로컬 Ollama. 코드가 PC 밖으로 나가지 않음 |
| `mock` | 가짜 응답. 화면과 흐름을 확인할 때 |

처음 실행할 때 설치·로그인된 도구를 찾아 하나를 고릅니다. 코드를 외부로 보낼 수 없는 환경이면 고급 설정에서 커밋 분석만 `ollama`, 나머지는 다른 엔진으로 둘 수 있습니다.
Claude 구독은 다른 Claude 사용과 한도를 함께 쓰므로, **사용량** 화면에서 하루 자동 분석 한도와 쉬는 시간을 정해 두세요. 직접 누르는 작업은 한도에 세지 않습니다.

## 문제 해결

| 증상 | 확인할 것 |
| --- | --- |
| `Java 17 or later was not found` | JDK 17+ 를 설치하거나, JDK 폴더 경로를 `java-home.txt` 에 한 줄로 적기 (Windows) |
| `Port 18080 was already in use` | 이미 켜져 있거나 다른 프로그램이 사용 중. `config/application.yml` 에서 포트 변경 |
| `Database may be already in use` | logCraft가 이미 켜져 있음. 하나만 실행 |
| 커밋이 안 모임 | 등록된 이메일이 `git log -1 --format=%ae` 와 같은지, 저장소 화면의 '스캔' 메시지 |
| `claude 명령을 실행하지 못했습니다` (codex 도 같음) | 설정 → AI 연결 → '다시 찾기'. 그래도 없으면 `where claude`(Windows) / `which claude` 결과를 고급 설정의 경로에 입력 |
| 화면에 `오류 번호: xxxxxxxx` | 콘솔 로그에서 같은 번호를 찾으면 원인이 있습니다 |
| `detected dubious ownership` (내보내기) | `git config --global --add safe.directory <내보내기 폴더>` |
| 다른 사이트에서 보낸 요청은 받지 않습니다 (403) | 주소창에 `127.0.0.1:18080` 으로 열었는지 |

## 개발

```
src/main/java/dev/logcraft/
  config/   설정 (yml 기본값 + 화면에서 바꾼 값), 데이터 폴더
  git/      JGit 스캔, diff 잘라내기, 저장소 찾기, 훅 설치
  llm/      엔진(claude-cli / codex-cli / anthropic / ollama / mock), 도구 감지, 입력 구분·비밀값 가림, 라우터, 사용량 기록
  service/  스캔·분석·작업·문서·비서·정제·내보내기·백업·한도·백그라운드 작업
  mapper/   MyBatis 매퍼
  support/  사용자에게 보여 줄 오류 문구, 404 예외
  web/      화면별 컨트롤러(요청·화면만), JSON API, 로컬 전용 필터, 화면·API 오류 처리
  demo/     데모 모드 (가상 시나리오, 데모 엔진, 데이터 생성)
src/main/resources/
  prompts/        버전 붙은 프롬프트 (docs/PROMPTS.md)
  demo/           데모용 가상 시나리오
  db/migration/   Flyway 스키마
  templates/ static/
```

```bash
./mvnw test      # 단위 테스트 + 데모 시나리오로 전체 흐름 통합 테스트 (LLM 불필요)
./mvnw package   # target/logcraft.jar

# README 화면 다시 찍기 (데모 모드로 띄워서 docs/images 에 저장)
pip install playwright pillow && python -m playwright install chromium
python scripts/capture_screenshots.py
```

Java 17 · Spring Boot 4.2 · MyBatis · H2 · Flyway · JGit · Thymeleaf

구조와 설계 결정: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · 프롬프트 관리: [docs/PROMPTS.md](docs/PROMPTS.md) · 변경 이력: [CHANGELOG.md](CHANGELOG.md)
