#!/bin/bash
# 打包后端 jar（页面一起打进去）：先打前端，再用 JDK 17 跑测试、打包。产物 server/target/aqjk.jar
#   bash server/build.sh          打包
#   bash server/build.sh run      打包后在本机用 dev 配置起服务（http://localhost:18080，库的连接从交接 md 读）
set -euo pipefail
cd "$(dirname "$0")/.."

# 用 JDK 17 打包、跑测试（和 128.4 上的一样；这台 Mac 默认的 JAVA_HOME 是 21）
if [ -x "$HOME/.local/opt/jdk-17/bin/java" ]; then
  export JAVA_HOME="$HOME/.local/opt/jdk-17"
fi
"$JAVA_HOME/bin/java" -version 2>&1 | head -1

# npm、Maven 都走国内镜像，不走代理
export NO_PROXY='*' no_proxy='*'

MVN_BIN="${MVN_BIN:-mvn}"
if ! command -v "$MVN_BIN" >/dev/null 2>&1 && [ -x "$HOME/.local/opt/apache-maven-3.9.9/bin/mvn" ]; then
  MVN_BIN="$HOME/.local/opt/apache-maven-3.9.9/bin/mvn"
fi

(cd web && npm run check)
(cd server && "$MVN_BIN" -q -B package)
ls -la server/target/aqjk.jar

if [ "${1:-}" = "run" ]; then
  cd server
  exec "$JAVA_HOME/bin/java" -jar target/aqjk.jar --spring.profiles.active=dev
fi
