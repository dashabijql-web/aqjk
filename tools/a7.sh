#!/bin/bash
# A7 上线后对账：连着跑 3 天，每天北京时间 00:08、10:00、16:00、22:30 各一次，跑完自动停用对账账号。
#   bash tools/a7.sh          在"终端"里开着别关（Mac 合盖、断网错过的，醒来补跑一次；中途关了再跑一遍就接着来）
#   bash tools/a7.sh --once   只马上跑一次，不停用账号
# 密码由人自己定、自己输：只在这个窗口的内存里，不写文件、不上命令行参数。第一次用时顺手把线上这个账号的密码设成它。
# 结果在 docs/对账/，一次一个文件；不一致的隔 2 分钟再跑一遍，两遍都不一致才算数。
# 线上后端的本机库（平台判的报警在里面）每次拷一份到临时目录、用完就删（里面有账号的密码散列，别留）。
# 本机试脚本：A7_LOCAL=1 A7_BASE=http://localhost:18080 A7_USER=a4all bash tools/a7.sh --once
set -uo pipefail
cd "$(dirname "$0")/.."
export NO_PROXY='*' no_proxy='*'
USER_NAME=${A7_USER:-a7check}
BASE=${A7_BASE:-http://10.208.128.4:18080}
LOCAL=${A7_LOCAL:-}
RUNS=12 # 3 天 × 4 次
OUT=docs/对账
DONE=$OUT/进度.txt
JDK=$HOME/.local/opt/jdk-17/bin/java; [ -x "$JDK" ] || JDK=java
jar() { find "$HOME/.m2/repository/$1" -name "$2" ! -name '*sources*' | sort | tail -1; }
CP="$(jar com/oracle/database/jdbc/ojdbc8 'ojdbc8-*.jar'):$(jar org/xerial/sqlite-jdbc 'sqlite-jdbc-*.jar')"
umask 077
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
trap 'echo; echo "停了。对账账号还开着，接着跑：bash tools/a7.sh"; exit 130' INT TERM
mkdir -p "$OUT"; touch "$DONE"

bj() { TZ=Asia/Shanghai date "$@"; }
# 在后端那台机器上跑账号命令
cli() {
  if [ -n "$LOCAL" ]; then (cd server && "$JDK" -jar target/aqjk.jar "$@" --db=data/aqjk.db)
  else ssh -o BatchMode=yes -o ConnectTimeout=15 128 "D:\\aqjk-api\\aqjk.cmd $* --utf8"; fi
}
fetch_db() {
  rm -f "$T"/aqjk.db*
  if [ -n "$LOCAL" ]; then cp server/data/aqjk.db "$T/" && { cp server/data/aqjk.db-wal "$T/" 2>/dev/null || true; }
  else scp -q -o BatchMode=yes -o ConnectTimeout=15 128:D:/aqjk-api/data/aqjk.db "$T/" && scp -q -o BatchMode=yes 128:D:/aqjk-api/data/aqjk.db-wal "$T/"; fi
}
# 表单请求：密码走 curl 的标准输入，不出现在命令行里。用法 post 路径 名=值 …
post() {
  local path=$1 kv v; shift
  rm -f "$T/ck"
  curl -s -m 15 -c "$T/ck" -o /dev/null "$BASE/api/auth/me"
  local x; x=$(awk '/XSRF-TOKEN/{print $7}' "$T/ck")
  for kv in "$@"; do v=${kv//\\/\\\\}; v=${v//\"/\\\"}; printf 'data-urlencode = "%s"\n' "$v"; done |
    curl -s -m 20 -b "$T/ck" -c "$T/ck" -H "X-XSRF-TOKEN: $x" -w '\n%{http_code}' -K - "$BASE$path"
}
can_login() { [ "$(post /api/auth/login "username=$USER_NAME" "password=$1" | tail -1)" = 200 ]; }

ask_password() {
  local p1 p2 tmp r
  while :; do
    echo "对账账号 $USER_NAME 的密码自己定一个：10 位以上，大写、小写、数字、符号至少三类，别带 aqjk、xkjt、123456 这种。"
    read -rsp "密码（输入时不显示）：" p1; echo
    [ -n "$p1" ] || continue
    if can_login "$p1"; then PW=$p1; echo "登录成功。"; return; fi
    read -rsp "还没用过这个密码，再输一遍就设成它：" p2; echo
    [ "$p1" = "$p2" ] || { echo "两遍不一样，重来。"; continue; }
    tmp="Zq7#$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 14)"
    printf '%s\n' "$tmp" | cli user passwd "$USER_NAME" --set --stdin >/dev/null || { echo "设临时密码没成（连不上服务器？），重来。"; continue; }
    r=$(post /api/auth/password "username=$USER_NAME" "oldPassword=$tmp" "newPassword=$p1")
    if [ "$(tail -1 <<<"$r")" = 200 ] && can_login "$p1"; then PW=$p1; echo "密码设好了，登录成功。"; return; fi
    echo "这个密码不行：$(head -1 <<<"$r" | sed -E 's/.*"message":"([^"]*)".*/\1/')"
  done
}

one() { # 跑一遍；0 = 全对，1 = 有不一致，其他 = 没跑成
  fetch_db || { echo "拷线上本机库没成（网络？）"; return 3; }
  "$JDK" -cp "$CP" tools/Reconcile.java "$USER_NAME" "$BASE" --local="$T/aqjk.db" <<<"$PW"
  local c=$?
  rm -f "$T"/aqjk.db*
  return $c
}
round() { # 一次对账（不一致再跑一遍），结果写文件
  local f c
  f="$OUT/$(bj +%Y%m%d-%H%M).txt"
  echo "北京时间 $(bj '+%F %T') 对账 $BASE" >"$f"
  one >>"$f" 2>&1; c=$?
  if [ $c -ne 0 ]; then
    echo "第一遍退出码 $c，2 分钟后再跑一遍" | tee -a "$f"
    sleep 120
    one >>"$f" 2>&1; c=$?
  fi
  echo "退出码 $c" >>"$f"
  echo "北京时间 $(bj '+%F %H:%M') $([ $c = 0 ] && echo 全对 || echo "有问题（退出码 $c）") → $f"
  return $c
}
# 从现在起下一个该跑的时刻（秒）
next_slot() {
  local now d h s; now=$(date +%s)
  for d in 0 1; do for h in 00:08 10:00 16:00 22:30; do
    s=$(TZ=Asia/Shanghai date -j -v+${d}d -f '%Y-%m-%d %H:%M:%S' "$(bj +%F) $h:00" +%s)
    [ "$s" -gt "$now" ] && { echo "$s"; return; }
  done; done
}

ask_password
echo "先跑一次看看……"
round
[ "${1:-}" = --once ] && exit
while [ "$(grep -c . "$DONE")" -lt $RUNS ]; do
  s=$(next_slot)
  echo "第 $(($(grep -c . "$DONE") + 1)) / $RUNS 次：北京时间 $(bj -r "$s" '+%m-%d %H:%M')（这台 Mac 的 $(date -r "$s" '+%m-%d %H:%M')）"
  while [ "$(date +%s)" -lt "$s" ]; do sleep 20; done
  round; c=$?
  [ $c -le 1 ] && echo "$(bj '+%F %H:%M') 退出码 $c" >>"$DONE" # 没跑成的（断网）不算次数
done
cli user disable "$USER_NAME" --yes >/dev/null && echo "3 天 $RUNS 次跑完了，对账账号已停用。" || echo "跑完了，但停用账号没成：告诉 Claude 一声。"
