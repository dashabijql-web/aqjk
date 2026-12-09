#!/bin/bash
# 离线语音包一键批量（2026-12-09）：在 HP战99 的 WSL 系统 vllm 里以 root 跑，工作目录 D:\qwen3-tts（先停小模型服务）
#   wsl -d vllm -u root -- bash /mnt/d/qwen3-tts/batch.sh
# 生成 → 起语音转文字核对 → 字错率超过 15% 的换种子重念一次、留错得少的 → 去静音转 Opus
# 跑完在 Windows 那边运行 D:\qwen3-tts\start-aimodels.ps1 恢复小模型服务（12-09 在脚本里用 schtasks.exe 恢复没生效）
# 再在 Mac 上用 pinyin_check.py 按拼音复查 check-final.tsv（语音转文字常把矿名听成同音字，按字对照会误报）
cd /mnt/d/qwen3-tts
export HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
exec > batch.log 2>&1
P=/opt/qwen3-tts/venv/bin/python
SPK=serena
INS='用沉稳、清晰、语速适中的广播播报语气说。'
asr_up() {
  bash /mnt/c/wsl/mode.sh asr > /dev/null 2>&1 &
  for i in $(seq 1 150); do curl -s -m 2 http://127.0.0.1:8901/health > /dev/null && echo "语音转文字起来了（${i}×2 秒）" && return 0; sleep 2; done
  echo "语音转文字 5 分钟没起来"; return 1
}
asr_down() { pkill -f "vllm serve /opt/models/Qwen3-ASR" ; sleep 8; pkill -9 -f "vllm serve /opt/models/Qwen3-ASR"; sleep 2; }
date
$P gen.py --list list.tsv --out wav --speaker $SPK --instruct "$INS" --batch 24 || { echo GEN-FAILED; exit 1; }
date
asr_up && $P check.py --list list.tsv --wav wav --out check-1.tsv
asr_down
RETRY=$(awk -F'\t' 'NR>1 && $2+0 > 0.15 {print $1}' check-1.tsv | paste -sd,)
if [ -n "$RETRY" ]; then
  echo "重念 $(echo $RETRY | tr ',' '\n' | wc -l) 句"
  $P gen.py --list list.tsv --out wav-retry --speaker $SPK --instruct "$INS" --batch 24 --seed 777 --redo --only $RETRY
  asr_up && $P check.py --list list.tsv --wav wav-retry --out check-2.tsv --only $RETRY
  asr_down
  $P pick.py --list list.tsv --wav wav --retry wav-retry --check check-1.tsv --check2 check-2.tsv --out check-final.tsv
else
  cp check-1.tsv check-final.tsv
fi
date
rm -rf pack && $P post.py --list list.tsv --wav wav --out pack/v1 --voice "Serena 播报" --instruct "$INS"
date
echo BATCH-DONE
