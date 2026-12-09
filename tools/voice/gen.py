# 离线语音包第 1 步：用 Qwen3-TTS 把 list.tsv 里的句子念成 wav（2026-12-09）
# 在 HP战99 上跑：WSL 系统 vllm 里的 /opt/qwen3-tts/venv（装法见 README.md），显卡要先空出来（停小模型服务）
#   /opt/qwen3-tts/venv/bin/python gen.py --list list.tsv --out /mnt/d/qwen3-tts/wav-serena --speaker serena [--instruct "..."]
# 已经有的 wav 跳过（中断了接着跑）；--only 只念这几个 id（样音、返工用）
import argparse
import csv
import os
import sys
import time

import soundfile as sf
import torch
from qwen_tts import Qwen3TTSModel

ap = argparse.ArgumentParser()
ap.add_argument('--list', required=True)
ap.add_argument('--out', required=True)
ap.add_argument('--model', default='/opt/qwen3-tts/models/Qwen3-TTS-12Hz-1.7B-CustomVoice')
ap.add_argument('--speaker', default='serena')
ap.add_argument('--instruct', default='')
ap.add_argument('--batch', type=int, default=12)
ap.add_argument('--seed', type=int, default=20261209)
ap.add_argument('--only', default='', help='逗号分隔的 id')
ap.add_argument('--redo', action='store_true', help='已经有的也重新念')
ap.add_argument('--max-new-tokens', type=int, default=360)  # 12Hz 编码，360 ≈ 30 秒，防止个别句子念个没完
args = ap.parse_args()

with open(args.list, encoding='utf-8') as f:
    rows = list(csv.DictReader(f, delimiter='\t'))
if args.only:
    want = set(args.only.split(','))
    rows = [r for r in rows if r['id'] in want]
os.makedirs(args.out, exist_ok=True)
todo = [r for r in rows if args.redo or not os.path.exists(os.path.join(args.out, r['id'] + '.wav'))]
todo.sort(key=lambda r: len(r['tts']))  # 长短差不多的放一批，省得短句陪着长句空等
print(f'要念 {len(todo)} 句（清单 {len(rows)} 句），说话人 {args.speaker}，语气提示 {args.instruct or "无"}', flush=True)
if not todo:
    sys.exit(0)

t0 = time.time()
model = Qwen3TTSModel.from_pretrained(args.model, device_map='cuda:0', dtype=torch.bfloat16, attn_implementation='sdpa')
print(f'模型载入 {time.time() - t0:.0f} 秒，说话人：{model.get_supported_speakers()}', flush=True)

t0 = time.time()
audio_s = 0.0
done = 0
for i in range(0, len(todo), args.batch):
    batch = todo[i:i + args.batch]
    torch.manual_seed(args.seed + i)
    wavs, sr = model.generate_custom_voice(
        text=[r['tts'] for r in batch], speaker=args.speaker, language='Chinese',
        instruct=args.instruct or None, max_new_tokens=args.max_new_tokens)
    for r, w in zip(batch, wavs):
        sf.write(os.path.join(args.out, r['id'] + '.wav'), w, sr, subtype='PCM_16')
        audio_s += len(w) / sr
    done += len(batch)
    el = time.time() - t0
    print(f'{done}/{len(todo)} 用时 {el:.0f} 秒，念出 {audio_s:.0f} 秒音频（{audio_s / el:.1f} 倍速），'
          f'显存峰值 {torch.cuda.max_memory_allocated() / 2**30:.1f}G，预计还要 {el / done * (len(todo) - done) / 60:.0f} 分钟', flush=True)
print('GEN-DONE', flush=True)
