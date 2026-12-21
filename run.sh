#!/bin/sh
# logCraft (http://127.0.0.1:18080) — macOS / Linux
# Java 17 이상이 필요합니다. JAVA_HOME 이 있으면 그 Java 를, 없으면 PATH 의 java 를 씁니다.
cd "$(dirname "$0")" || exit 1
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if ! "$JAVA" -version 2>&1 | grep -Eq 'version "(1[7-9]|[2-9][0-9])'; then
  echo "[ERROR] Java 17 이상을 찾지 못했습니다. JDK 17+ 를 설치하거나 JAVA_HOME 을 지정하세요."
  exit 1
fi
JAR=target/logcraft.jar
if [ -f logcraft.jar ] && [ ! -f pom.xml ]; then
  # 릴리스 zip: 소스 없이 logcraft.jar 만 있으면 빌드하지 않고 그대로 실행 (JRE 로도 됨)
  JAR=logcraft.jar
# jar 가 없거나, git pull 등으로 소스가 jar 보다 새로우면 다시 빌드
elif [ ! -f "$JAR" ] || [ -n "$(find src pom.xml -newer "$JAR" -type f 2>/dev/null | head -n 1)" ]; then
  echo "[INFO] 빌드 중... (처음 실행이거나 소스가 바뀜, 1~3분)"
  ./mvnw -q package -DskipTests || { echo "[ERROR] 빌드 실패"; exit 1; }
fi
echo "[INFO] 실행합니다. 브라우저에서 http://127.0.0.1:18080 을 여세요. (끄려면 Ctrl+C)"
# 브라우저는 열지 않는다 (직접 --app.open-browser 를 주면 그 값을 쓴다: 두 번 주면 스프링이 "false,false" 로 받아 시작하지 못함)
case " $* " in
  *" --app.open-browser"*) exec "$JAVA" -Dfile.encoding=UTF-8 -jar "$JAR" "$@" ;;
  *) exec "$JAVA" -Dfile.encoding=UTF-8 -jar "$JAR" --app.open-browser=false "$@" ;;
esac
