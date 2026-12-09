# 离线语音包第 2 步：wav → 去头尾静音、音量拉齐 → Ogg Opus（2026-12-09）
# 在 HP战99 上跑（/opt/qwen3-tts/venv，要 imageio-ffmpeg 带的 ffmpeg）：
#   post.py --list list.tsv --wav /mnt/d/qwen3-tts/wav-serena --out /mnt/d/qwen3-tts/pack/v1 --voice "Serena"
#   样音（按页面的拼法把几段接起来）：post.py ... --concat "id1,id2,+id3,id4" --concat-out sample.wav
#     id 前面带 + 表示这段前面是两条报警之间的长停顿，否则是短停顿（和 web/src/utils/voiceText.js 的 GAP_SHORT、GAP_LONG 一样）
import argparse
import csv
import datetime
import json
import os
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor

import imageio_ffmpeg
import numpy as np
import soundfile as sf

GAP_SHORT, GAP_LONG = 0.12, 0.32
ap = argparse.ArgumentParser()
ap.add_argument('--list', required=True)
ap.add_argument('--wav', required=True)
ap.add_argument('--out', help='Opus 和 index.json 放哪')
ap.add_argument('--voice', default='')
ap.add_argument('--instruct', default='')
ap.add_argument('--bitrate', default='24k')
ap.add_argument('--concat', default='')
ap.add_argument('--concat-out', default='')
args = ap.parse_args()
FF = imageio_ffmpeg.get_ffmpeg_exe()


def clean(w, sr):
    """去头尾静音（留 30ms / 80ms），按有声部分的响度拉到 -20 dBFS，峰值不超过 -1 dBFS，首尾 8ms 淡入淡出"""
    if w.ndim > 1:
        w = w.mean(axis=1)
    hop = int(sr * 0.01)
    n = len(w) // hop
    rms = np.sqrt(np.mean(w[:n * hop].reshape(n, hop) ** 2, axis=1) + 1e-12)
    thr = max(rms.max() * 10 ** (-40 / 20), 1e-4)
    on = np.where(rms > thr)[0]
    if not len(on):
        return w[:0], 0.0
    a = max(0, on[0] * hop - int(sr * 0.03))
    b = min(len(w), (on[-1] + 1) * hop + int(sr * 0.08))
    w = w[a:b].astype(np.float64)
    voiced = rms[on[0]:on[-1] + 1]
    level = np.sqrt(np.mean(voiced[voiced > thr] ** 2))
    g = 10 ** (-20 / 20) / level
    g = min(g, 10 ** (-1 / 20) / (np.abs(w).max() + 1e-9))
    w *= g
    f = int(sr * 0.008)
    w[:f] *= np.linspace(0, 1, f)
    w[-f:] *= np.linspace(1, 0, f)
    return w.astype(np.float32), len(w) / sr


with open(args.list, encoding='utf-8') as f:
    rows = {r['id']: r for r in csv.DictReader(f, delimiter='\t')}

if args.concat:
    parts, sr0 = [], None
    for k, tok in enumerate(args.concat.split(',')):
        long_gap = tok.startswith('+')
        w, sr = sf.read(os.path.join(args.wav, tok.lstrip('+') + '.wav'))
        w, _ = clean(w, sr)
        sr0 = sr0 or sr
        if k:
            parts.append(np.zeros(int(sr * (GAP_LONG if long_gap else GAP_SHORT)), np.float32))
        parts.append(w)
    sf.write(args.concat_out, np.concatenate(parts), sr0, subtype='PCM_16')
    print('样音', args.concat_out)
    raise SystemExit

os.makedirs(args.out, exist_ok=True)
report = []


def one(r):
    src = os.path.join(args.wav, r['id'] + '.wav')
    if not os.path.exists(src):
        return r['id'], None, '没有 wav'
    w, sr = sf.read(src)
    w, dur = clean(w, sr)
    if dur < 0.2:
        return r['id'], dur, '几乎没声音'
    with tempfile.NamedTemporaryFile(suffix='.wav') as t:
        sf.write(t.name, w, sr, subtype='PCM_16')
        subprocess.run([FF, '-v', 'error', '-y', '-i', t.name, '-c:a', 'libopus', '-b:a', args.bitrate, '-ac', '1',
                        '-application', 'audio', os.path.join(args.out, r['id'] + '.ogg')], check=True)
    # 粗查念多了、念少了：按字数估一个合理时长（汉字约每秒 3～6 个）
    chars = sum(1 for c in r['tts'] if '一' <= c <= '鿿') + 0.5 * sum(1 for c in r['tts'] if c.isascii() and c.isalnum())
    odd = '偏长' if dur > chars / 2.2 + 1.0 else '偏短' if dur < chars / 7.5 else ''
    return r['id'], dur, odd


with ThreadPoolExecutor(8) as ex:
    for rid, dur, odd in ex.map(one, rows.values()):
        report.append((rid, dur, odd))
bad = [x for x in report if x[2]]
size = sum(os.path.getsize(os.path.join(args.out, f)) for f in os.listdir(args.out) if f.endswith('.ogg'))
info = {'voice': args.voice, 'instruct': args.instruct, 'model': 'Qwen3-TTS-12Hz-1.7B-CustomVoice', 'bitrate': args.bitrate,
        'count': len(report) - len([x for x in report if x[1] is None]), 'bytes': size,
        'generated': datetime.datetime.now().strftime('%Y-%m-%d %H:%M')}
with open(os.path.join(args.out, 'index.json'), 'w', encoding='utf-8') as f:
    json.dump(info, f, ensure_ascii=False)
with open(os.path.join(args.out, '..', 'post-report.tsv'), 'w', encoding='utf-8') as f:
    for rid, dur, odd in report:
        f.write(f"{rid}\t{'' if dur is None else f'{dur:.2f}'}\t{odd}\t{rows[rid]['key']}\n")
print(json.dumps(info, ensure_ascii=False))
print(f'要看一下的 {len(bad)} 句：')
for rid, dur, odd in bad[:60]:
    print(' ', rid, dur, odd, rows[rid]['key'])
print('POST-DONE')
