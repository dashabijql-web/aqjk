#!/bin/bash
# 部署到 10.208.128.4。**部署前先问用户**（领导可能正在看）。前提：`ssh 128` 能免密登录。
#
# 2026-12-10 A1b 起：新平台是独立的 jar 服务（WinSW 服务 aqjk-api，目录 D:\aqjk-api，端口 18080），页面也在 jar 里。
# 这个脚本做的事：
#   1. bash server/build.sh（打前端、跑后端测试、出 server/target/aqjk.jar）
#   2. 传到 D:/aqjk-api/aqjk.jar.new，核对校验值
#   3. 停服务 → 旧 jar 改名 aqjk.jar.prev → 换上新的 → 起服务 → 等 /api/health 回 UP（看里面的版本时间是不是这次打包的）
# 重启后内存里的会话没了：勾了记住我的电脑下一次轮询自动续上，没勾的回登录页（要重新输密码）。
# 回滚：ssh 128 后  D:\aqjk-api\aqjk-api.exe stop ; 把 aqjk.jar.prev 改回 aqjk.jar ; D:\aqjk-api\aqjk-api.exe start
#
# **不再动 Tomcat**：Tomcat 的 webapps\aqjk 只剩一个跳转页（server/tomcat-redirect/index.html），
# 别再往里放前端——那份不用登录就能看（12-10 前的做法，旧前端备份在 128.4 的 D:\aqjk-backup-tomcat-20261210）。
set -euo pipefail
cd "$(dirname "$0")"
export NO_PROXY='*' no_proxy='*'

bash server/build.sh
JAR=server/target/aqjk.jar
SHA=$(shasum -a 256 "$JAR" | cut -c1-16 | tr a-f A-F)
BUILT=$(unzip -p "$JAR" META-INF/build-info.properties | sed -n 's/^build.time=//p' | tr -d '\\')
echo "这次打包：${BUILT}，sha256 前 16 位 ${SHA}"

t0=$(date +%s)
scp -q "$JAR" 128:D:/aqjk-api/aqjk.jar.new
echo "传完 $(( $(date +%s) - t0 )) 秒"

ssh -o BatchMode=yes 128 "
\$ErrorActionPreference = 'Stop'
Set-Location D:\\aqjk-api
\$h = (Get-FileHash aqjk.jar.new -Algorithm SHA256).Hash.Substring(0, 16)
if (\$h -ne '$SHA') { throw \"校验值对不上：\$h\" }
.\\aqjk-api.exe stop | Out-Null
for (\$i = 0; \$i -lt 30 -and (Get-Service aqjk-api).Status -ne 'Stopped'; \$i++) { Start-Sleep 1 }
if (Test-Path aqjk.jar.prev) { Remove-Item aqjk.jar.prev }
Move-Item aqjk.jar aqjk.jar.prev
Move-Item aqjk.jar.new aqjk.jar
.\\aqjk-api.exe start | Out-Null
'service restarted'
"

# 等健康检查回 UP（启动约 6 秒）
for i in $(seq 1 60); do
  h=$(curl -s -m 3 http://10.208.128.4:18080/api/health || true)
  case "$h" in *UP*) v=$(echo "$h" | sed -n 's/.*"version":"\([^"]*\)".*/\1/p'); break;; esac
  sleep 1
done
echo "http://10.208.128.4:18080/api/health -> ${h:-没响应}"
curl -s -m 10 -o /dev/null -w "旧地址（Tomcat 跳转页） -> %{http_code}\n" http://10.208.128.4:8080/aqjk/
curl -s -m 10 -o /dev/null -w "旧 xjlw -> %{http_code}\n" http://10.208.128.4:8080/xjlw/layuicms/login.html
