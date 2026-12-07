#!/bin/bash
# 打包前端并部署到 10.208.128.4 的 Tomcat（webapps\aqjk）。不重启 Tomcat，不动 xjlw 等其他应用。
# 用法：bash code/aqjk/deploy.sh      前提：`ssh 128` 能免密登录（2026-12-07 开通）
set -e
cd "$(dirname "$0")/web"
npx vite build
REMOTE='D:/apache-tomcat-9.0.12-windows-x64/apache-tomcat-9.0.12/webapps'
ssh -o BatchMode=yes 128 "if (Test-Path '$REMOTE/aqjk') { Remove-Item '$REMOTE/aqjk' -Recurse -Force }"
scp -q -r dist "128:$REMOTE/aqjk"
sleep 3
NO_PROXY='*' no_proxy='*' curl -s -m 10 -o /dev/null -w "http://10.208.128.4:8080/aqjk/ -> %{http_code}\n" http://10.208.128.4:8080/aqjk/
NO_PROXY='*' no_proxy='*' curl -s -m 10 -o /dev/null -w "旧 xjlw -> %{http_code}\n" http://10.208.128.4:8080/xjlw/layuicms/login.html
