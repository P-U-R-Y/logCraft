---
name: dev-cycle
description: 설계 → Codex 반박 → 구현 → 확인 → Codex 검토 → 수정 → PR → CI → 합치기까지 한 번에 진행한다
argument-hint: <할 일>
disable-model-invocation: true
allowed-tools: Bash(codex exec --sandbox read-only *), PowerShell(codex exec --sandbox read-only *), Bash(gh pr checks *), PowerShell(gh pr checks *), Bash(gh pr create *), PowerShell(gh pr create *), Bash(gh pr merge * --merge --match-head-commit *), PowerShell(gh pr merge * --merge --match-head-commit *)
---

할 일: $ARGUMENTS

코드를 고치는 것은 Claude 뿐이다. Codex 는 읽기만 한다. 아래 순서를 건너뛰지 않는다.
**중간에 묻지 않고 끝까지 간다.** 사용자는 자리에 없을 수 있다. 정할 것이 있으면 되돌리기 쉬운 쪽을 고르고 보고에 적는다.

멈추고 묻는 경우는 이것뿐이다:
- 저장된 데이터를 지우거나 바꾼다 (DB 마이그레이션 포함)
- PC 밖으로 나가는 내용이나 보안 설정이 달라진다
- 요구가 두 가지로 읽히고, 잘못 고르면 대부분 다시 해야 한다
- 확인이 계속 실패하거나 Codex 검토를 받을 수 없다

## 시작하기 전에
- `git status` 가 깨끗한지 본다. 끝나지 않은 변경이 있으면 건드리지 말고 멈춰서 알린다.
- `git switch main`, `git pull --ff-only` 뒤에 작업 브랜치를 만든다.
- `gh auth status` 를 본다. 로그인이 안 되어 있으면 push 까지만 할 수 있다고 처음에 알린다.

## 진행 상황 남기기
사용자는 옆 창에서 `.work/progress.log` 를 보고 있다. 이 파일은 지우거나 새로 쓰지 않고 **뒤에 붙이기만** 한다 (지우면 보던 창이 끊긴다).
단계가 바뀔 때와 멈출 때 UTF-8 한 줄을 붙인다: `[14:05] 3/6 구현과 확인 - 테스트 실행 중`
PowerShell 이면 `Add-Content -Encoding utf8` 을 쓴다. `>>` 는 한글이 깨질 수 있다.
단계: 1/6 설계, 2/6 설계 반박, 3/6 구현과 확인, 4/6 검토와 수정, 5/6 올리기, 6/6 CI 와 합치기

## 1. 설계
`.work/plan.md` 에 적는다: 목적, 바꿀 곳, 버린 대안과 이유, 끝났다고 볼 기준(확인할 수 있는 문장), 하지 않을 것.

## Codex 부르는 법
Codex 가 명령을 실행해 파일을 읽는 것에 기대지 않는다 (Windows 에서 읽기가 막히거나 결과가 비는 일이 있다).
**필요한 내용을 파일 하나에 모아 표준 입력으로 준다.**

1. `.work/request.md` 를 UTF-8 로 만든다: 지시문, `AGENTS.md` 의 검토 규칙, 그 단계에서 볼 내용. PowerShell 의 `>` 는 한글이 깨질 수 있어 쓰지 않는다.
   첫 줄은 `아래 내용만으로 검토한다. 파일을 읽거나 명령을 실행하지 않아도 된다. 한국어로 답한다.`
2. 이전 결과 파일을 지우고 실행한다. PowerShell 이면 `cmd /c "... < 파일"` 로 감싼다.
```
codex exec --sandbox read-only --disable shell_tool --disable unified_exec --disable view_image --model gpt-6-luna --effort high --ephemeral --config approval_policy=never -o .work/review.md - < .work/request.md 2>> .work/progress.log
```
   `--disable` 세 개는 Codex 가 PC 의 파일을 읽지 못하게 한다. `read-only` 는 쓰기만 막는다. 하나라도 빼지 않고, 이 옵션 때문에 실패하면 빼고 돌리지 말고 멈춰서 알린다.
   Codex 의 진행 내용은 표준 오류로 나오므로 끝의 `2>>` 로 옆 창에 보인다. 실패했을 때의 오류도 거기서 읽는다.
   이 모델을 쓸 수 없거나 한도에 닿았으면 다른 모델로 바꾸지 말고 멈춰서 알린다.
3. `.work/review.md` 가 없거나 비었거나, 준 내용을 구체적으로 짚지 않으면 검토하지 않은 것이다. 종료 코드 0 도 믿지 않는다. 한 번만 다시 하고, 또 그러면 멈춰서 알린다.

`.env`, 키, 개인 정보가 든 파일은 `request.md` 에 넣지 않는다.

## 2. 설계 반박 (1회)
볼 내용: `.work/plan.md` 전체와 고칠 파일의 관련 부분.
지시문: 틀린 가정, 데이터 손실, 실패하는 경우, 더 단순한 대안을 찾는다. 설계를 바꿀 만한 것만 파일과 함께 적는다.

지적을 코드에서 확인해 `.work/plan.md` 에 반영하거나, 반영하지 않은 이유를 적는다.
고친 계획을 세 줄로 알리고 이어서 구현한다. 위의 멈추는 경우면 승인을 받는다.

## 3. 구현과 확인
브랜치에서 구현하고 `AGENTS.md` 의 '끝났다고 말하는 기준'을 모두 만족시킨다.
전체 테스트와 브라우저 점검은 6의 CI 가 하므로 PC 에서 되풀이하지 않는다. Python 이나 브라우저를 새로 받지 않는다.
확인이 실패한 상태로 검토에 넘기지 않는다.

## 4. 검토와 수정 (최대 2회)
볼 내용: `.work/plan.md` 의 끝났다고 볼 기준, main 과의 차이 전체, 차이만 봐서는 뜻을 알 수 없는 주변 코드.
차이는 새 파일까지 담기게 만든다: `git add -N .` 다음 `git diff main --output=.work/diff.txt`
지시문: 검토 규칙으로 보고, 끝났다고 볼 기준마다 구현과 테스트가 있는지 확인한다. 형식은 지적하지 않는다. 없으면 없다고 한다.

- 지적마다 코드나 테스트로 사실인지 확인한다. 사실이면 고치고 3의 확인을 다시 돌린다.
- 고친 것이 있을 때만 한 번 더 검토한다. 두 번째 뒤에도 남은 것은 고치지 말고 사용자에게 넘긴다.

## 5. 보고하고 올리기
브랜치에 커밋한다. 그다음 보고한다.
바뀐 것, 확인 결과, 검토한 Codex 모델, 지적별 처리(고침 / 받아들이지 않음과 이유), 남은 위험을 짧게 적는다.
합치기까지 갈지, PR 에서 멈출지도 이때 적는다. 사용자가 push 를 허용할 때 알고 정해야 한다.

**PR 까지만 만들고 합치지 않는 경우**
- 남은 지적이 있다
- `.claude/`, `.github/`, `AGENTS.md`, `CLAUDE.md` 를 고쳤다 (자동화가 자기 규칙을 스스로 바꾸지 않게)
- `db/migration/` 에 파일을 더했다 (합치면 되돌리기 어렵다)

실패한 확인이 있으면 올리지 않는다. 없으면 `git push -u origin <브랜치>` 를 실행한다. 이때 뜨는 확인 창이 사용자의 결정이다.
허용은 PR 을 만들고 CI 가 모두 통과하면 main 에 합치는 것까지의 허락이다. 거절하면 거기서 끝낸다.

## 6. CI 와 합치기
웹 화면을 열지 않고 `gh` 로 한다.

1. 본문을 `.work/pr.md` 에 쓰고 `gh pr create --base main --head <브랜치> --title "..." --body-file .work/pr.md`
2. `gh pr checks <번호> --watch --fail-fast` 로 기다린다 (명령 제한 시간 10분). 막 만든 PR 이라 검사가 없다고 나오면 잠시 뒤 다시 한다.
3. 끝나면 `gh pr checks <번호>` 로 `build (ubuntu-latest)`, `build (windows-latest)`, `e2e (ubuntu-latest)`, `package (windows-latest)` 네 개가 **모두 pass** 인지 센다. 하나라도 없거나 건너뛰었으면 합치지 않는다.
4. `gh pr merge <번호> --merge --match-head-commit <확인한 커밋의 전체 SHA>`. `--admin` 과 `--auto` 는 쓰지 않는다.
5. `git switch main`, `git pull --ff-only`, `git branch -d <브랜치>` 로 정리하고, PR 주소와 합쳐진 커밋을 알린다.

CI 가 실패하면 `gh run view <실행 번호> --log-failed` 로 원인을 찾아 고치고, 3의 확인을 다시 한 뒤 push 한다. 두 번까지만 한다.
코드 탓이 아닌 일시 오류로 보이면 근거를 적고 `gh run rerun <실행 번호> --failed` 를 한 번만 쓴다. 테스트를 빼거나 느슨하게 해서 통과시키지 않는다.
태그와 main 직접 push 는 하지 않는다.

codex 명령이 실패하면(로그인, 한도) 검토한 것처럼 넘어가지 말고 멈춰서 알린다.
