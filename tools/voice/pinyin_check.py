# 离线语音包：用拼音（不分声调、平翘舌、前后鼻音、n/l）重新对照核对结果，同音字不算错，挑出真念错的（2026-12-09）
# 语音转文字没有上下文，矿名、地名常听成同音字（森泰→砷钛、九煤→九枚），按字对照会误报一大片
#   python pinyin_check.py check-final.tsv [门槛 0.12] → 打印可疑的，写 suspect.txt（id 逗号分隔，给 gen.py --only）
import csv
import re
import sys

from pypinyin import lazy_pinyin

sys.path.insert(0, __file__.rsplit('/', 1)[0])
src = open(__file__.rsplit('/', 1)[0] + '/check.py', encoding='utf-8').read()
D = '零一二三四五六七八九'
exec(src[src.index('def cn_int'):src.index('def cer')])  # 和 check.py 同一套写法统一（数字转汉字等）


def fuzzy(t):
    out = []
    for s in lazy_pinyin(norm(t)):
        s = re.sub(r'^([zcs])h', r'\1', s)
        s = re.sub(r'^n', 'l', s)
        s = re.sub(r'(e|i)ng$', r'\1n', s)
        s = re.sub(r'ang$', 'an', s)
        out.append(s)
    return out


def dist(a, b):
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


th = float(sys.argv[2]) if len(sys.argv) > 2 else 0.12
rows = list(csv.DictReader(open(sys.argv[1], encoding='utf-8'), delimiter='\t'))
sus = []
for r in rows:
    a, b = fuzzy(r['tts']), fuzzy(r['heard'])
    e = dist(a, b) / max(1, len(a))
    extra = len(b) - len(a)
    if e > th or abs(extra) >= 3:
        sus.append((e, extra, r))
sus.sort(key=lambda x: -x[0])
for e, extra, r in sus:
    print(f"{e:.2f} {extra:+d} | {r['tts']} | {r['heard']}")
open(sys.argv[1].rsplit('/', 1)[0] + '/suspect.txt', 'w').write(','.join(r['id'] for _, _, r in sus))
print(f'共 {len(rows)} 句，按拼音对照可疑的 {len(sus)} 句')
