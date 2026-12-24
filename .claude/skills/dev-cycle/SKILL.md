---
name: dev-cycle
description: 설계 → Codex 반박 → 구현 → 확인 → Codex 검토 → 수정까지 한 번에 진행한다
argument-hint: <할 일>
disable-model-invocation: true
allowed-tools: Bash(codex exec --sandbox read-only *), PowerShell(codex exec --sandbox read-only *)
---

할 일: $ARGUMENTS

코드를 고치는 것은 Claude 뿐이다. Codex 는 읽기만 한다. 아래 순서를 건너뛰지 않는다.

## 1. 설계
`.work/plan.md` 에 적는다: 목적, 바꿀 곳, 버린 대안과 이유, 끝났다고 볼 기준(확인할 수 있는 문장), 하지 않을 것.
뜻이 갈리는 요구는 여기서 사용자에게 묻는다.

## Codex 부르는 법
Codex 가 명령을 실행해 파일을 읽는 것에 기대지 않는다 (Windows 에서 읽기가 막히거나 결과가 비는 일이 있다).
**필요한 내용을 파일 하나에 모아 표준 입력으로 준다.**

1. `.work/request.md` 를 UTF-8 로 만든다: 지시문, `AGENTS.md` 의 검토 규칙, 그 단계에서 볼 내용. PowerShell 의 `>` 는 한글이 깨질 수 있어 쓰지 않는다.
   첫 줄은 `아래 내용만으로 검토한다. 파일을 읽거나 명령을 실행하지 않아도 된다. 한국어로 답한다.`
2. 이전 결과 파일을 지우고 실행한다. PowerShell 이면 `cmd /c "... < 파일"` 로 감싼다.
```
codex exec --sandbox read-only --model gpt-6.2-sol --effort medium --ephemeral --config approval_policy=never -o .work/review.md - < .work/request.md
```
   계정에서 이 모델을 쓸 수 없다는 오류면 `--model gpt-6-luna --effort high` 로 바꾸고, 이번 작업이 끝날 때까지 그대로 쓴다.
   한도에 닿은 것이면 모델을 바꾸지 말고 멈춰서 알린다.
3. `.work/review.md` 가 없거나 비었거나, 준 내용을 구체적으로 짚지 않으면 검토하지 않은 것이다. 종료 코드 0 도 믿지 않는다. 한 번만 다시 하고, 또 그러면 멈춰서 알린다.

`.env`, 키, 개인 정보가 든 파일은 `request.md` 에 넣지 않는다.

## 2. 설계 반박 (1회)
볼 내용: `.work/plan.md` 전체와 고칠 파일의 관련 부분.
지시문: 틀린 가정, 데이터 손실, 실패하는 경우, 더 단순한 대안을 찾는다. 설계를 바꿀 만한 것만 파일과 함께 적는다.

지적을 코드에서 확인해 `.work/plan.md` 에 반영하거나, 반영하지 않은 이유를 적는다.
고친 계획을 사용자에게 보여 주고 **승인을 받은 뒤** 구현한다.

## 3. 구현과 확인
브랜치에서 구현하고 `AGENTS.md` 의 '끝났다고 말하는 기준'을 모두 만족시킨다.
확인이 실패한 상태로 검토에 넘기지 않는다.

## 4. 검토와 수정 (최대 2회)
볼 내용: `.work/plan.md` 의 끝났다고 볼 기준, main 과의 차이 전체, 차이만 봐서는 뜻을 알 수 없는 주변 코드.
차이는 새 파일까지 담기게 만든다: `git add -N .` 다음 `git diff main --output=.work/diff.txt`
지시문: 검토 규칙으로 보고, 끝났다고 볼 기준마다 구현과 테스트가 있는지 확인한다. 형식은 지적하지 않는다. 없으면 없다고 한다.

- 지적마다 코드나 테스트로 사실인지 확인한다. 사실이면 고치고 3의 확인을 다시 돌린다.
- 고친 것이 있을 때만 한 번 더 검토한다. 두 번째 뒤에도 남은 것은 고치지 말고 사용자에게 넘긴다.

## 5. 보고하고 멈춤
바뀐 것, 확인 결과, 검토한 Codex 모델, 지적별 처리(고침 / 받아들이지 않음과 이유), 남은 위험을 짧게 적는다.
push·태그·합치기는 하지 않는다.

codex 명령이 실패하면(로그인, 한도) 검토한 것처럼 넘어가지 말고 멈춰서 알린다.
