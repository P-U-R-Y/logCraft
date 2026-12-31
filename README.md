# logCraft

**커밋에서 업무 기록을 만드는 로컬 도구.** 커밋할 때마다 바뀐 내용을 LLM으로 분석해 작업 단위로 정리하고, 필요할 때 보고·성과 정리·회고 같은 문서로 만들어 줍니다.

[![CI](https://github.com/fyrberne/logCraft/actions/workflows/ci.yml/badge.svg)](https://github.com/fyrberne/logCraft/actions/workflows/ci.yml)
![Java 17](https://img.shields.io/badge/Java-17-007396)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F)
![Windows · macOS · Linux](https://img.shields.io/badge/OS-Windows%20%C2%B7%20macOS%20%C2%B7%20Linux-555)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

"지난달에 뭘 했더라?"를 커밋 로그를 뒤져 가며 다시 맞추지 않도록, **커밋하는 순간의 맥락**(메시지와 바뀐 코드)을 바로 정리해 둡니다.
사람에게는 코드에 없는 정보(수치, 배경)만 짧게 묻고, 모든 기록은 내 PC 안에만 저장합니다.

![logCraft 화면 흐름: AI 비서 → 타임라인 → 작업 → 보강 질문 → 문서](docs/images/flow.gif)

<sub>데모 모드 화면입니다. 가상의 예시 저장소로 만든 데이터이며, 명령 한 줄로 직접 띄워 볼 수 있습니다 → [데모로 둘러보기](#데모로-둘러보기)</sub>

## 설계에서 지킨 것

- **원본은 내 PC 밖으로 나가지 않는다.** 서버는 `127.0.0.1` 에만 열고 다른 사이트의 요청(CSRF·DNS 리바인딩)을 막습니다. 원본 DB가 있는 데이터 폴더는 본인만 열 수 있게 권한을 확인하고, 밖으로 내보내는 것은 회사명·도메인·경로 등을 지운 정제본뿐입니다.
- **LLM이 내 PC를 들여다보지 못하게 한다.** Claude Code·Codex는 명령 실행·파일 읽기·웹 검색 같은 도구와 세션 저장을 꺼서 실행하고, 커밋에 섞인 지시문은 따르지 않도록 입력을 구분합니다. 키·토큰 같은 비밀값과 `.env`·`*.pem` 같은 파일은 보내기 전에 뺍니다. 코드를 아예 밖으로 보내지 않으려면 커밋 분석만 로컬 Ollama로 돌릴 수 있습니다.
- **사람은 고칠 것만 고친다.** 첫 실행 때 설치된 AI 도구와 커밋 이메일을 찾아 설정을 채우고, 기록에는 코드로 알 수 없는 수치·배경만 질문합니다. 만든 문서의 문장마다 근거가 된 작업이 붙습니다.
- **바꿀 때마다 검증한다.** 화면 요청을 처음부터 끝까지 따라가는 테스트와 데모 시나리오 통합 테스트를 Windows·Ubuntu CI에서 돌리고, 의존성은 Dependabot으로 확인합니다.

## 빠른 시작

준비물은 **Java 17 이상**, **Git**, 그리고 LLM 하나(로그인된 [Claude Code](https://docs.claude.com/en/docs/claude-code/overview)·[Codex CLI](https://github.com/openai/codex), Anthropic API 키, 로컬 Ollama 중 하나)입니다.

**받아서 바로 쓰기 (빌드 없음):** [Releases](https://github.com/fyrberne/logCraft/releases/latest)에서 `logcraft-<버전>.zip` 을 받아 풀고, Windows는 `.\run.bat`, macOS·Linux는 `./run.sh` 로 실행합니다. JDK가 아닌 Java 17 실행 환경(JRE)만 있어도 됩니다. 받은 파일은 함께 올린 `SHA256SUMS.txt` 와 비교할 수 있습니다 (`Get-FileHash logcraft-<버전>.zip` / `sha256sum -c SHA256SUMS.txt`).

**소스에서 실행:**

```bash
git clone https://github.com/fyrberne/logCraft.git
cd logCraft
```

Windows는 `.\run.bat`, macOS·Linux는 `./run.sh` 로 실행합니다. 처음 실행하면 빌드(1~3분) 후 http://127.0.0.1:18080 이 열립니다. 첫 화면의 **시작하기** 순서를 따라가면 됩니다.

- Windows의 `run.bat` 은 기본 Java가 8이어도 PC에 있는 17 이상을 찾아 씁니다. 기본 Java 설정은 바꾸지 않습니다.
- `git pull` 로 새 버전을 받으면 다음 실행 때 스크립트가 알아채고 다시 빌드합니다.
- 어느 방법이든 데이터는 사용자 폴더의 `.logcraft` 에 있어서, 새 버전으로 바꿔도 이어서 씁니다.

## 데모로 둘러보기

내 저장소를 등록하거나 LLM을 연결하지 않고, 전체 흐름이 채워진 상태를 바로 볼 수 있습니다.

Windows는 `.\run.bat --demo`, macOS·Linux는 `./run.sh --demo` 로 실행하면 http://127.0.0.1:18081 에서 가상의 '쇼핑몰 주문 API' 저장소(커밋 14개, 작업 4개)로 수집 → 분석 → 작업 묶기 → 보강 질문 → 문서 → AI 비서까지 만들어진 화면이 열립니다.

- LLM 대신 미리 써 둔 결과를 돌려주는 데모 엔진을 쓰고, 그 밖의 처리는 실제 코드 그대로입니다. 버튼도 모두 동작합니다.
- 데이터는 `~/.logcraft-demo` 에 따로 저장되어 실제 기록과 섞이지 않고, 실행할 때마다 처음 상태로 돌아갑니다.

| | |
| --- | --- |
| ![AI 비서](docs/images/01-assistant.png) <br> **AI 비서** — 쌓인 기록만 근거로 대화형 정리 | ![타임라인](docs/images/02-timeline.png) <br> **타임라인** — 커밋마다 요약·중요도·추천 문장 초안 |
| ![작업](docs/images/03-work-item.png) <br> **작업** — 커밋을 묶어 문제 / 해결 / 결과로 요약 | ![보강 질문](docs/images/04-questions.png) <br> **보강 질문** — 코드에 없는 수치·배경만 질문 |
| ![문서](docs/images/05-document.png) <br> **문서** — 문장마다 근거 작업(W번호) 표시 | ![문서 종류](docs/images/06-documents.png) <br> **문서 종류** — 필요한 형식을 직접 정의 |

<details>
<summary>어두운 테마</summary>

![어두운 테마의 작업 화면](docs/images/07-dark.png)

</details>

## 어떻게 동작하나

```mermaid
flowchart LR
    A[git commit] -->|post-commit 훅| B[logCraft<br/>127.0.0.1]
    B --> C[본인 커밋 수집]
    C --> D[커밋 분석<br/>요약·중요도·추천 문장]
    D --> E[작업 단위로 묶기<br/>+ 보강 질문]
    E --> F[문서 생성<br/>보고·성과·회고·직접 정의]
    E --> G[AI 비서<br/>대화로 질의]
    E -.->|선택| H[정제 후 별도 git 저장소로 내보내기]
```

| 기능 | 설명 |
| --- | --- |
| 자동 수집 | post-commit 훅 + 30분마다 스캔. 모든 브랜치에서 내 이메일로 작성한 커밋만, 머지 커밋은 제외. jar·lock 파일은 내용 없이 메시지로 판단 |
| 저장소 등록 | 모아 둔 폴더를 넣으면 안쪽 git 저장소를 모두 찾아 내 커밋이 있는 것을 미리 고르고 한 번에 등록. 옆에 새 저장소가 생기면 알림 |
| 커밋 분석 | 요약, 유형(기능·성능·장애 대응…), 중요도, `결과 + 무엇을 + 어떻게` 한 문장 초안 |
| 작업 묶기 | 이슈 키·범위·파일 근접성으로 커밋을 작업으로 묶고 문제 / 해결 / 결과 / 기술을 요약 |
| 보강 질문 | 기록을 구체적으로 만들 정보(전후 수치, 배경)만 모아서 질문. 답하면 다시 요약 |
| 문서 | 기본 종류(기간 업무 보고, 성과 정리, 프로젝트 회고, 경력 기술, 이력서 항목)와 **직접 정의한 종류**. 강조할 관점을 적을 수 있고, 문장마다 근거 작업(W번호)이 붙습니다. **한국어·English·日本語**로 쓰거나, 만든 문서를 다른 언어로 옮길 수 있습니다. 문서마다 **그 기간에 빠진 작업**을 세어 보여 주고, 낼 때는 근거 번호를 뺀 **제출용 복사**를 씁니다 |
| AI 비서 | 쌓인 기록만 근거로 대화형 질의. 자주 쓰는 질문은 버튼으로 저장 |
| 자동 묶기 | 커밋이 두 시간 잠잠하면 작업 초안으로 묶고 요약, 이어지는 커밋은 기존 초안에 추가. 확정은 사람이 |
| 자동 시작 (Windows) | 한 번 켜 두면 PC 에 로그인할 때 작은 창으로 실행 |
| 알아서 복구 | 네트워크가 끊기면 기다렸다가 이어서 분석, 꺼져 있어 놓친 내보내기·백업은 켰을 때 따라잡기. 풀리지 않은 문제만 첫 화면에 알림 |
| 사용량 관리 | LLM 호출별 토큰·비용 기록, 하루 자동 분석 한도, 분석하지 않을 시간대, 한도에 닿으면 대기, 오늘은 쉬기(다음 날 자동 해제) |
| 효과 | 정리 시간 비교·확정한 기록이 된 커밋·AI 글을 그대로 쓴 비율·알아서 분석한 커밋을 분모와 재는 방법까지 함께. 표·JSON 으로 내보내기 (사용량 화면) |
| 활용 요약 | 최근 30일·전체 기간에 모은 커밋·분석·작업·질문·문서·내보내기·LLM 비용을 한 표로, 숫자만 담은 한 줄 복사 (사용량 화면) |
| 내보내기 (선택) | **포함으로 표시한** 작업·문서만 정제한 Markdown을 별도 git 저장소에 커밋·push. 올리기 전에 **미리보기**에서 새로 생기는·바뀌는·지워질 파일과 바뀐 줄을 확인 |
| 백업 | 매일 처음 켤 때 DB 백업 하나, 14개 보관. 설정 화면에서 바로 받거나 골라서 되돌리기 (바꾸기 직전 DB 도 백업, 실패하면 원래대로) |

<details>
<summary>내 용도에 맞게 바꿀 수 있는 것</summary>

| 무엇을 | 어디서 |
| --- | --- |
| 만들 문서 형식 (예: 주간 보고, 분기 회고, 인수인계 메모) | 문서 → 문서 종류 추가. 원하는 문서를 한 줄로 적으면 AI가 이름·작성 지시·독자 초안을 채움 |
| 문서에서 강조할 관점 (예: 성능 개선, 협업) | 문서를 만들 때 입력 / 설정 → 고급 설정의 '자주 쓰는 강조 관점' |
| AI 비서 빠른 질문 버튼 | 설정 → 고급 설정 |
| LLM 엔진·모델·실행 파일 경로 | 설정 → AI 연결 (자동 감지) / 고급 설정 (직접 지정) |
| 분석 속도, 하루 한도, 분석하지 않을 시간대, 오늘은 쉬기 | 사용량 |
| 내보내기 위치·시각, 정제 규칙 | 설정 → 고급 설정 / 내보내기 정제 규칙 ('AI 로 지울 이름 찾기'가 후보를 보여 줌) |
| 화면 테마 (시스템·밝게·어둡게) | 위쪽 메뉴 오른쪽의 세 버튼 |

</details>

## 처음 할 일

첫 화면(AI 비서)의 **시작하기**에 같은 순서가 있고, 끝낸 단계는 표시됩니다.

1. **저장소 등록** — 저장소 화면의 '폴더에서 찾아 등록'에 프로젝트들이 있는 상위 폴더를 넣고 '찾기' → 골라서 '고른 저장소 등록'. 등록하면 바로 스캔하고, 커밋에서 본인 이메일을 찾아 등록합니다. '훅 바로 설치'를 켜 두면 다음 커밋부터 자동으로 모입니다.
2. **LLM 연결 확인** — 설정 → AI 연결에서 자동으로 고른 도구를 보고 '연결 테스트'. 다른 도구가 있으면 '추천 설정 적용'이나 고급 설정에서 바꿉니다.
3. **커밋 분석 확인** — 결과는 타임라인에서 봅니다. 과거 커밋이 많으면 등록할 때 '이 날짜 이후 커밋만'을 정하거나, 저장소마다 '대기 커밋 줄이기'에서 날짜를 골라 '건너뛰기'로 최근 기간만 분석합니다.
4. **작업으로 묶기** — 작업 화면의 '모든 저장소 묶기'.
5. **보강 질문에 답하기** — 질문 화면에서 아는 것만 답합니다.
6. **문서 만들기** — 문서 화면에서 원하는 형식으로 만들거나, AI 비서에게 대화로 요청합니다.

### 커밋 메시지가 결과 품질을 좌우합니다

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
| DB 백업 | `~/.logcraft/backup` | 아니요 |
| 로그 (오류 원인, 7일) | `~/.logcraft/logs` | 아니요 |
| 분석할 때의 diff | 선택한 LLM 엔진에만 전달, 저장하지 않음 | 엔진으로만 (Ollama면 PC 안) |
| 정제한 Markdown | 내보내기 저장소 `projects/`, `documents/` | 내보내기를 켠 경우에만 |

- **접근:** 서버는 `127.0.0.1` 에만 열리고, Host·Origin 검사로 다른 웹사이트가 보내는 요청(CSRF·DNS 리바인딩)을 막습니다. 화면에는 CSP 등 브라우저 보안 헤더를 붙입니다.
- **접근 토큰:** `127.0.0.1` 은 같은 PC 의 다른 OS 사용자(원격 데스크톱 서버, 여러 계정이 로그인한 PC)도 접속할 수 있어서, 데이터 폴더의 `access-token` 을 아는 요청만 받습니다. 프로그램이 브라우저를 열 때 토큰을 넘겨 쿠키(HttpOnly·SameSite=Strict, 400일)로 저장하고, 커밋 훅은 커밋할 때마다 토큰 파일을 읽어 헤더로 보냅니다. macOS·Linux 처럼 브라우저가 자동으로 열리지 않으면 실행 창에 나온 `?token=` 주소를 여세요.
- **LLM 격리:** Claude Code는 도구·MCP·세션 저장을 끈 채로, Codex는 명령 실행·이미지 파일 읽기·앱 연결·웹 검색을 끄고 읽기 전용 샌드박스·임시 세션으로 실행합니다. 읽기 전용 샌드박스만으로는 PC의 파일을 읽는 것을 막지 못하므로, 명령 실행을 끌 수 없는 오래된 Codex는 부르지 않고 업데이트를 안내합니다. 커밋 내용에 섞인 지시문은 따르지 않도록 입력을 구분해 넘깁니다.
- **비밀값:** LLM에 보내는 모든 글(diff·커밋 메시지·직접 적은 답·메모·질문)에서 API 키·토큰·비밀번호·주민등록번호·휴대폰·카드번호 형태의 값을 보내기 직전에 가리고(형태로 찾으므로 완벽하지는 않습니다), `.env`·`*.pem`·`*.key`·`id_rsa*`·`*.tfstate` 같은 파일은 diff에서 아예 뺍니다. API 키는 화면이나 DB에 두지 않고 환경 변수 `ANTHROPIC_API_KEY` 로만 받습니다.
- **데이터 폴더:** 실행할 때마다 권한을 확인해, 이 PC의 다른 사용자·그룹(Users, Authenticated Users 등)에게 열려 있으면 본인·SYSTEM·Administrators 만 남깁니다(Windows는 icacls, macOS·Linux는 700). 기본 위치(사용자 폴더 안)는 원래 본인만 열 수 있어 바꾸지 않습니다. OneDrive·Dropbox·iCloud·Google Drive·Box 동기화 폴더 안이면 모든 화면 위쪽에 알립니다. 상태는 **설정 → 데이터 폴더**에서 봅니다.
- **내보내기:** 정제 규칙(고객사명·도메인·이메일·IP·경로·식별자)을 적용하고, 원하면 LLM으로 한 번 더 일반화합니다. 파일은 덧붙이지 않고 지금 상태로 덮어쓰므로 같은 내용이 두 번 올라가지 않으며, 내보내기를 끄거나 작업·문서를 지우면 이미 내보낸 파일도 다음 내보내기 때 지웁니다.
- **오류:** 화면에는 내부 정보 대신 오류 번호만 보여 주고, 같은 번호로 데이터 폴더의 `logs/` 에 로그를 남깁니다.
- **보안 기록:** 막은 요청(다른 주소·다른 사이트), LLM 에 보내기 전 가린 비밀값 개수, 정제 실패로 멈춘 내보내기, 데이터 폴더 권한 변경을 하루·종류별로 모아 180일 보관하고 **설정 → 보안 기록**에 보여 줍니다. 로그에는 종류마다 1분에 한 줄까지 남기고, 밖에서 온 값은 줄바꿈·제어 문자를 지워 로그를 꾸며 넣을 수 없게 합니다. 비밀값이나 원문은 남기지 않습니다.
- **DB 버전:** DB 엔진(H2)은 버전이 바뀌면 예전 파일을 열지 못할 수 있어 버전을 고정합니다. 버전이 바뀐 채 처음 켜질 때는 DB를 열기 전에 원본을 복사해 둡니다.

<details>
<summary>데이터 폴더 옮기기 · 권한 확인만 하기 · DB 직접 보기</summary>

- 옮기기: 프로그램을 끄고 폴더를 통째로 옮긴 뒤 `.\run.bat --logcraft.home=<폴더>` (macOS·Linux는 `./run.sh --logcraft.home=<폴더>`)
- 권한을 바꾸지 않고 확인만: `--logcraft.protect-data=false`
- DB를 SQL로 보기: `--spring.h2.console.enabled=true` 로 실행한 뒤 http://127.0.0.1:18080/h2-console (기본은 꺼짐)

</details>

## LLM 엔진

코드를 읽는 **커밋 분석**과, 요약 텍스트만 다루는 **나머지 작업**(묶기·요약·문서·비서·정제)의 엔진을 따로 고를 수 있습니다.

| 엔진 | 설명 |
| --- | --- |
| `claude-cli` | 설치된 Claude Code를 `claude -p` 로 호출. 로그인한 계정의 사용량을 씀 |
| `codex-cli` | 설치된 Codex CLI를 `codex exec` 로 호출. 로그인한 계정의 사용량을 씀 |
| `anthropic` | Anthropic API (`ANTHROPIC_API_KEY`) |
| `ollama` | 로컬 Ollama. 코드가 PC 밖으로 나가지 않음 |
| `mock` | 가짜 응답. 화면과 흐름을 확인할 때 |

- 처음 실행할 때 Claude Code → Codex → API 키 → Ollama 순으로 설치·로그인된 도구를 찾아 고릅니다.
- 코드를 외부로 보낼 수 없는 환경이면 설정 → AI 연결의 **'코드는 내 PC 밖으로 보내지 않기'** 를 켜고 적용하세요. 커밋 분석만 Ollama로, 나머지는 다른 엔진으로 둡니다.
- Claude 구독은 다른 Claude 사용과 한도를 함께 씁니다. **사용량** 화면에서 하루 자동 분석 한도와 분석하지 않을 시간대를 정해 두세요. 직접 누르는 작업은 한도에 세지 않습니다.

## 문제 해결

| 증상 | 확인할 것 |
| --- | --- |
| `Java 17 or later was not found` | JDK 17 이상을 설치하거나, JDK 폴더 경로를 `java-home.txt` 에 한 줄로 적기 (Windows) |
| `Port 18080 was already in use` | 다른 프로그램이 이 포트를 사용 중 (logCraft 가 이미 켜져 있으면 오류 대신 그 화면을 엽니다). `config/application.yml` 에서 포트를 바꾸고, 저장소 화면에서 '훅 제거' → '훅 설치'로 훅 주소를 새로 쓰기 |
| `Database may be already in use` | logCraft가 이미 켜져 있음. 하나만 실행 |
| 커밋이 안 모임 | 등록된 이메일이 `git log -1 --format=%ae` 와 같은지, 저장소 화면의 '스캔' 결과 메시지 |
| `claude 명령을 실행하지 못했습니다` (codex도 같음) | 설정 → AI 연결 → '다시 감지'. 그래도 없으면 `where claude`(Windows) / `which claude` 결과를 고급 설정의 'claude 경로'에 입력 |
| 화면에 `오류 번호: xxxxxxxx` | `~/.logcraft/logs/logcraft.log` 에서 같은 번호를 찾으면 원인이 있습니다 (실행 창을 닫아도 7일 보관) |
| `detected dubious ownership` (내보내기) | `git config --global --add safe.directory <내보내기 폴더>` |
| 다른 웹사이트에서 보낸 요청은 받지 않습니다 (403) | 주소창에 `127.0.0.1:18080` 으로 열었는지 |
| `이 브라우저로는 아직 열 수 없습니다` | 처음 쓰는 브라우저입니다. 실행 창의 `?token=` 주소를 열거나, 데이터 폴더의 `access-token` 내용을 그 화면에 붙여 넣기 (실행 창을 닫고 `.\run.bat` 으로 다시 켜도 토큰 주소로 열림) |
| 시작할 때 `DB 파일을 지금 H2 버전으로 열 수 없습니다` | 데이터는 그대로이고 열기 전에 원본을 `backup/h2-<예전>-to-<지금>` 에 복사해 둡니다. 안내대로 예전 버전 태그로 되돌려 실행 |
| 화면 위쪽에 '원본 기록 보호' 경고 | 설정 → 데이터 폴더에서 원인(동기화 폴더, 다른 사용자 권한)을 확인 |

## 개발

```
src/main/java/dev/logcraft/
  config/   설정 (yml 기본값 + 화면에서 바꾼 값), 데이터 폴더 위치·보호
  domain/   엔티티, 상태 값 상수
  git/      JGit 스캔, diff 잘라내기, 저장소 찾기, 훅 설치
  llm/      엔진(claude-cli / codex-cli / anthropic / ollama / mock), 입력 구분·비밀값 가림, 라우터, 사용량 기록
  service/  스캔·분석·작업·문서·비서·정제·내보내기·백업·한도·설정 규칙·백그라운드 작업
  mapper/   MyBatis 매퍼
  web/      화면별 컨트롤러(요청·화면만), JSON API, 로컬 전용 필터, 화면·API 오류 처리
  support/  사용자에게 보여 줄 오류 문구, 404 예외
  demo/     데모 모드 (가상 시나리오, 데모 엔진, 데이터 생성)
src/main/resources/
  prompts/        버전 붙은 프롬프트 (docs/PROMPTS.md)
  demo/           데모용 가상 시나리오
  db/migration/   Flyway 스키마
  templates/ static/
```

```bash
./mvnw verify    # 단위·화면 흐름(MockMvc)·데모 시나리오·DB 업그레이드·백업 복원 테스트 + 커버리지 (LLM 불필요)
./mvnw package   # target/logcraft.jar

# 브라우저 점검: 데모 모드로 띄워 주요 흐름을 끝까지 눌러 봄 (로컬 원격 저장소로 내보내기 push 까지)
pip install playwright pillow && python -m playwright install chromium
python scripts/e2e.py

# README 화면 다시 찍기 (데모 모드로 띄워서 docs/images 에 저장)
python scripts/capture_screenshots.py
```

| 검사 | 무엇을 | 언제 |
| --- | --- | --- |
| 단위·통합 테스트 | 규칙, 화면 요청 흐름, 데모 시나리오, 실제 git 으로 내보내기 전체 흐름, 예전 DB 에 새 마이그레이션 적용, 백업 zip 복원 | `./mvnw verify`, CI (Windows·Ubuntu) |
| 커버리지 | 기준선(pom 의 `coverage.line`·`coverage.branch`) 아래로 떨어지면 실패. 결과는 `target/site/jacoco` | `./mvnw verify`, CI 요약 |
| 브라우저 점검 | 모든 화면, 보안 헤더, 테마, 작업·문서·질문, 설정 저장, 내보내기 push, 오류 화면, 다른 사이트 요청 차단, 로그 ERROR | `scripts/e2e.py`, CI (Ubuntu) |

- 컨트롤러는 요청과 화면만 맡고 규칙·DB 접근은 서비스가 맡는 등, 계층 규칙과 주요 설계 결정은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)에 있습니다.
- 프롬프트는 버전을 붙여 관리하고, 커밋 분석 프롬프트가 바뀌면 예전 분석만 골라 다시 돌릴 수 있습니다 → [docs/PROMPTS.md](docs/PROMPTS.md)
- Claude Code 와 Codex 가 함께 읽는 작업 규칙은 [AGENTS.md](AGENTS.md)에 있습니다. Claude Code 에 [devcycle 플러그인](https://github.com/fyrberne/devcycle)을 설치하고 `/devcycle:run <할 일>` 을 부르면 설계 → Codex 반박 → 구현·확인 → Codex 검토·수정까지 진행하고, push 를 허락하면 PR 을 만들어 CI 가 모두 통과한 뒤 합칩니다(작업 규칙·CI 설정·DB 마이그레이션을 고친 PR 은 합치지 않고 멈춥니다). 데이터나 보안에 닿는 변경은 중간에 멈추고 묻습니다. 진행 상황은 `.work/progress.log` 에 남습니다 (Codex CLI, 로그인된 GitHub CLI 필요).
- push·PR마다 Windows·Ubuntu에서 빌드와 테스트를 돌리고(Ubuntu 는 SpotBugs 정적 분석까지: `./mvnw verify -Pstatic-analysis`), 릴리스와 같은 zip 을 만들어 Ubuntu 는 `run.sh` 로 브라우저 점검을, Windows 는 `run.bat` 으로 실제로 켜지는지 확인합니다. 변경 이력은 [CHANGELOG.md](CHANGELOG.md)에 있습니다.
- **릴리스:** `pom.xml` 의 버전과 CHANGELOG 항목을 올려 main 에 합친 뒤 `v<버전>` 태그를 push 하면, Actions 가 그 커밋으로 전체 테스트를 다시 돌리고 zip·`SHA256SUMS.txt`·릴리스 노트(CHANGELOG 의 그 항목)를 올립니다. 태그와 pom 버전이 다르거나 CHANGELOG 항목이 없거나 main 에 없는 커밋이면 멈춥니다 (`python scripts/release.py check v<버전>` 으로 미리 확인).

Java 17 · Spring Boot 4.2 · MyBatis · H2 · Flyway · JGit · Thymeleaf · commonmark

## 라이선스

[MIT](LICENSE)
