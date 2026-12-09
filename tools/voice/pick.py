# 离线语音包：核对后重念过的句子，两版里挑字错率低的留下（2026-12-09）
#   pick.py --list list.tsv --wav wav --retry wav-retry --check check-1.tsv --check2 check-2.tsv --out check-final.tsv
import argparse
import csv
import shutil

ap = argparse.ArgumentParser()
for k in ['list', 'wav', 'retry', 'check', 'check2', 'out']:
    ap.add_argument('--' + k, required=True)
args = ap.parse_args()
read = lambda p: {r['id']: r for r in csv.DictReader(open(p, encoding='utf-8'), delimiter='\t')}
c1, c2 = read(args.check), read(args.check2)
better = 0
for rid, r2 in c2.items():
    if float(r2['cer']) < float(c1[rid]['cer']):
        shutil.copy(f'{args.retry}/{rid}.wav', f'{args.wav}/{rid}.wav')
        c1[rid] = r2
        better += 1
with open(args.out, 'w', encoding='utf-8') as f:
    f.write('id\tcer\tkey\ttts\theard\n')
    for r in sorted(c1.values(), key=lambda r: -float(r['cer'])):
        f.write('\t'.join([r['id'], r['cer'], r['key'], r['tts'], r['heard']]) + '\n')
bad = [r for r in c1.values() if float(r['cer']) > 0.1]
print(f'重念 {len(c2)} 句，换成新版的 {better} 句；最后字错率超过 10% 的还有 {len(bad)} 句，明细 {args.out}')
