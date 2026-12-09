#!/bin/bash
# 样音：Vivian、Serena 各原样和"播报语气"两版，同一句报警词按页面的拼法接起来；再测一下批量生成的速度
cd /mnt/d/qwen3-tts
export HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
exec > samples.log 2>&1
P=/opt/qwen3-tts/venv/bin/python
IDS=r4vu2fbrxz,1k1pkstind3,1qacs70r500,25yabseejn5,77hzys50er,15tq154o4p
CAT=r4vu2fbrxz,1k1pkstind3,1qacs70r500,25yabseejn5,+77hzys50er,15tq154o4p
INS='用沉稳、清晰、语速适中的广播播报语气说。'
mkdir -p samples
for v in vivian serena; do
  $P gen.py --list list.tsv --out wav-s-$v --speaker $v --only $IDS
  $P gen.py --list list.tsv --out wav-s-$v-bobao --speaker $v --instruct "$INS" --only $IDS
  $P post.py --list list.tsv --wav wav-s-$v --concat $CAT --concat-out samples/$v.wav
  $P post.py --list list.tsv --wav wav-s-$v-bobao --concat $CAT --concat-out samples/$v-bobao.wav
done
# 速度：随便挑 64 句（位置句、读数句各一半），一批 16 句
SPEED=$(awk -F'\t' 'NR>1 && ($2=="位置"||$2=="读数CO") && NR%40==0 {print $1}' list.tsv | head -64 | paste -sd,)
$P gen.py --list list.tsv --out wav-speedtest --speaker serena --batch 16 --only $SPEED
date
echo SAMPLES-DONE
