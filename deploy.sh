#!/bin/bash
# 打包前端并部署到 10.208.128.4 的 Tomcat（webapps\aqjk）。不重启 Tomcat，不动 xjlw 等其他应用。
# 用法：bash code/aqjk/deploy.sh      前提：`ssh 128` 能免密登录（2026-12-07 开通）
set -e
cd "$(dirname "$0")/web"
npx vite build
REMOTE='D:/apache-tomcat-9.0.12-windows-x64/apache-tomcat-9.0.12/webapps'
STAGE='D:/apache-tomcat-9.0.12-windows-x64/apache-tomcat-9.0.12/aqjk-upload' # 在 webapps 外面，Tomcat 不会去部署它
# 12-09 起带离线语音包（3 千多个小文件）：scp 一个个拷 9 分钟才拷一半，改成打成一个 zip 传过去、在服务器上用 .NET 解压到临时目录，
# 再删旧的、改名换上，页面只空窗几秒。zip 用 Python 打（文件名有中文时会标 UTF-8，.NET 4.5 解出来不乱码）
ZIP="$(mktemp -d)/aqjk-dist.zip"
python3 -c "import os,sys,zipfile
z=zipfile.ZipFile(sys.argv[1],'w',zipfile.ZIP_DEFLATED)
for d,_,fs in os.walk('dist'):
    for f in fs: p=os.path.join(d,f); z.write(p,os.path.relpath(p,'dist'))
z.close()" "$ZIP"
t0=$(date +%s)
scp -q "$ZIP" "128:$STAGE.zip"
ssh -o BatchMode=yes 128 "if (Test-Path '$STAGE') { Remove-Item '$STAGE' -Recurse -Force }; Add-Type -AssemblyName System.IO.Compression.FileSystem; [IO.Compression.ZipFile]::ExtractToDirectory('$STAGE.zip', '$STAGE'); Remove-Item '$STAGE.zip'"
echo "传完、解压完 $(find dist -type f | wc -l | tr -d ' ') 个文件，用了 $(( $(date +%s) - t0 )) 秒"
ssh -o BatchMode=yes 128 "if (Test-Path '$REMOTE/aqjk') { Remove-Item '$REMOTE/aqjk' -Recurse -Force }; Move-Item '$STAGE' '$REMOTE/aqjk'"
# Tomcat 发现新目录后要几秒才重新加载（12-09 一次超过 3 秒，先返回了 404）：每秒查一次，最多 30 秒
for i in $(seq 1 30); do
  code=$(NO_PROXY='*' no_proxy='*' curl -s -m 5 -o /dev/null -w "%{http_code}" http://10.208.128.4:8080/aqjk/)
  [ "$code" = 200 ] && break
  sleep 1
done
echo "http://10.208.128.4:8080/aqjk/ -> ${code}（等了约 ${i} 秒）"
NO_PROXY='*' no_proxy='*' curl -s -m 10 -o /dev/null -w "旧 xjlw -> %{http_code}\n" http://10.208.128.4:8080/xjlw/layuicms/login.html
