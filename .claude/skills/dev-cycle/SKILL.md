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

## 2. 설계 반박 (1회)
```
codex exec --sandbox read-only -o .work/design-review.md "Read .work/plan.md and the code it touches. Challenge the design: wrong assumptions, data loss, failure cases, simpler alternatives. Report only what would change the design, with file references. Answer in Korean."
```
지적을 코드에서 확인해 `.work/plan.md` 에 반영하거나, 반영하지 않은 이유를 적는다.
고친 계획을 사용자에게 보여 주고 **승인을 받은 뒤** 구현한다.

## 3. 구현과 확인
브랜치에서 구현하고 `AGENTS.md` 의 '끝났다고 말하는 기준'을 모두 만족시킨다.
확인이 실패한 상태로 검토에 넘기지 않는다.

## 4. 검토와 수정 (최대 2회)
```
codex exec --sandbox read-only -o .work/code-review.md "Review all changes on this branch against main, including uncommitted and untracked files, using the Code Review Rules in AGENTS.md. Check that every completion criterion in .work/plan.md is met and tested. Skip style. If there is nothing to fix, say so. Answer in Korean."
```
- 지적마다 코드나 테스트로 사실인지 확인한다. 사실이면 고치고 3의 확인을 다시 돌린다.
- 고친 것이 있을 때만 한 번 더 검토한다. 두 번째 뒤에도 남은 것은 고치지 말고 사용자에게 넘긴다.

## 5. 보고하고 멈춤
바뀐 것, 확인 결과, Codex 지적별 처리(고침 / 받아들이지 않음과 이유), 남은 위험을 짧게 적는다.
push·태그·합치기는 하지 않는다.

codex 가 입력을 기다리며 멈추면 표준 입력을 닫고 다시 실행한다 (Bash 는 끝에 `< /dev/null`).
codex 명령이 실패하면(로그인, 한도) 검토한 것처럼 넘어가지 말고 멈춰서 알린다.
