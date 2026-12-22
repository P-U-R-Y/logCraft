#!/usr/bin/env bash
# Maven 실행을 감싼다. Maven Central 이 잠깐 요청을 거부(HTTP 429)하거나 내려받기가 끊겨 실패한 경우에만
# 잠시 기다렸다가 다시 돌린다. 테스트 실패 같은 다른 실패는 그대로 실패시킨다.
#   사용: scripts/mvnw-retry.sh -B -ntp verify
set -u
attempts=3
wait=60
log=$(mktemp)
for i in $(seq 1 "$attempts"); do
  ./mvnw "$@" 2>&1 | tee "$log"
  code=${PIPESTATUS[0]}
  [ "$code" -eq 0 ] && { rm -f "$log"; exit 0; }
  if grep -qE "status 429|Too Many Requests|Could not transfer artifact|Failed to collect dependencies|Could not resolve dependencies|Connection reset|Read timed out" "$log" \
     && ! grep -qE "There are test failures|Tests run:.*(Failures|Errors): [1-9]|COMPILATION ERROR|failed with [0-9]+ bugs|Coverage checks have not been met" "$log"; then
    if [ "$i" -lt "$attempts" ]; then
      echo "::warning::의존성 내려받기 실패 (Maven Central). ${wait}초 뒤 다시 시도합니다 ($i/$attempts)"
      sleep "$wait"
      wait=$((wait * 2))
      continue
    fi
  fi
  rm -f "$log"
  exit "$code"
done
