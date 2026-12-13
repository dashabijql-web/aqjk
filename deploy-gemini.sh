#!/bin/bash
# 并行部署 Gemini 独立版本到 10.208.128.4 的 D:\aqjk-gemini（端口 18082，WinSW 服务 aqjk-gemini）。
# 绝不触碰 D:\aqjk-api（端口 18080，供领导并行对比）。前提：`ssh 128` 能免密登录。
set -euo pipefail
cd "$(dirname "$0")"
export NO_PROXY='*' no_proxy='*'

if [ "${SKIP_BUILD:-0}" != "1" ]; then
  bash server/build.sh
fi

JAR=server/target/aqjk.jar
SHA=$(shasum -a 256 "$JAR" | cut -c1-16 | tr a-f A-F)
BUILT=$(unzip -p "$JAR" META-INF/build-info.properties | sed -n 's/^build.time=//p' | tr -d '\\')
echo "本次部署（Gemini 18082）：${BUILT}，sha256 前 16 位 ${SHA}"

t0=$(date +%s)
scp -q "$JAR" 128:D:/aqjk-gemini/aqjk.jar.new
echo "传完 $(( $(date +%s) - t0 )) 秒"

ssh -o BatchMode=yes 128 "
\$ErrorActionPreference = 'Stop'
Set-Location D:\\aqjk-gemini
\$h = (Get-FileHash aqjk.jar.new -Algorithm SHA256).Hash.Substring(0, 16)
if (\$h -ne '$SHA') { throw \"校验值对不上：\$h\" }
if ((Get-Service aqjk-gemini -ErrorAction SilentlyContinue).Status -eq 'Running') {
  .\\aqjk-gemini.exe stop | Out-Null
  for (\$i = 0; \$i -lt 30 -and (Get-Service aqjk-gemini).Status -ne 'Stopped'; \$i++) { Start-Sleep 1 }
}
if (Test-Path aqjk.jar.prev) { Remove-Item aqjk.jar.prev }
if (Test-Path aqjk.jar) { Move-Item aqjk.jar aqjk.jar.prev }
Move-Item aqjk.jar.new aqjk.jar
.\\aqjk-gemini.exe start | Out-Null
'aqjk-gemini restarted'
"

for i in $(seq 1 60); do
  h=$(curl -s -m 3 http://10.208.128.4:18082/api/health || true)
  case "$h" in *UP*) break;; esac
  sleep 1
done
echo "Gemini (18082) /api/health -> ${h:-没响应}"
h0=$(curl -s -m 3 http://10.208.128.4:18080/api/health || true)
echo "原有版 (18080) /api/health -> ${h0:-没响应}"
