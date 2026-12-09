# 离线语音包第 3 步：用 Qwen3-ASR 把每句听一遍，和该念的字对照，挑出念错、漏念、多念的（2026-12-09）
# 在 HP战99 上跑：先在 WSL 系统 vllm 里起语音转文字（bash /mnt/c/wsl/mode.sh asr，只有本机连得上 8901），再
#   check.py --list list.tsv --wav /mnt/d/qwen3-tts/wav-serena --out /mnt/d/qwen3-tts/check-serena.tsv
# 对照前两边都统一写法：去标点空格、"%"写成"百分之"、阿拉伯数字转汉字（4 位以上逐位念，和页面的 spoken() 一样）、"两"当"二"
import argparse
import csv
import json
import re
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

ap = argparse.ArgumentParser()
ap.add_argument('--list', required=True)
ap.add_argument('--wav', required=True)
ap.add_argument('--out', required=True)
ap.add_argument('--url', default='http://127.0.0.1:8901/v1/audio/transcriptions')
ap.add_argument('--only', default='')
args = ap.parse_args()

D = '零一二三四五六七八九'


def cn_int(n):
    if n == 0:
        return '零'
    if n >= 10000:
        return ''.join(D[int(c)] for c in str(n))
    s, units, started, zero = '', [(1000, '千'), (100, '百'), (10, '十'), (1, '')], False, False
    for u, name in units:
        d = n // u % 10
        if d:
            if zero:
                s += '零'
            s += ('' if (u == 10 and d == 1 and not started) else D[d]) + name
            started, zero = True, False
        elif started:
            zero = True
    return s


def norm(t):
    t = t.lower().replace('两', '二').replace('幺', '一')
    t = re.sub(r'(\d+(?:\.\d+)?)\s*%', r'百分之\1', t)
    t = re.sub(r'\d+\.\d+', lambda m: cn_int(int(m.group().split('.')[0])) + '点' + ''.join(D[int(c)] for c in m.group().split('.')[1]), t)
    t = re.sub(r'\d+', lambda m: ''.join(D[int(c)] for c in m.group()) if len(m.group()) >= 4 else cn_int(int(m.group())), t)
    return re.sub(r'[^\w]|_', '', t)


def cer(a, b):
    if not a:
        return 1.0
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1] / len(a)


def asr(path):
    boundary = uuid.uuid4().hex
    with open(path, 'rb') as f:
        audio = f.read()
    body = b''
    for k, v in [('model', 'Qwen3-ASR-1.7B'), ('temperature', '0'), ('response_format', 'json')]:
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode()
    body += f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="a.wav"\r\nContent-Type: audio/wav\r\n\r\n'.encode()
    body += audio + f'\r\n--{boundary}--\r\n'.encode()
    req = urllib.request.Request(args.url, body, {'Content-Type': f'multipart/form-data; boundary={boundary}'})
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))  # 本机地址，不走代理
    text = json.load(opener.open(req, timeout=120))['text']
    return re.sub(r'^language \w+<asr_text>', '', text).strip()  # Qwen3-ASR 会在前面带语种标记


with open(args.list, encoding='utf-8') as f:
    rows = list(csv.DictReader(f, delimiter='\t'))
if args.only:
    want = set(args.only.split(','))
    rows = [r for r in rows if r['id'] in want]


def one(r):
    try:
        heard = asr(f"{args.wav}/{r['id']}.wav")
    except Exception as e:
        heard = f'!出错 {e}'
    return r, heard, cer(norm(r['tts']), norm(heard))


bad = 0
with open(args.out, 'w', encoding='utf-8') as out, ThreadPoolExecutor(8) as ex:
    out.write('id\tcer\tkey\ttts\theard\n')
    for r, heard, c in ex.map(one, rows):
        out.write(f"{r['id']}\t{c:.2f}\t{r['key']}\t{r['tts']}\t{heard}\n")
        if c > 0.1:
            bad += 1
print(f'核对 {len(rows)} 句，字错率超过 10% 的 {bad} 句，明细 {args.out}')
print('CHECK-DONE')
