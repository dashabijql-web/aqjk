"""连续相同读数时长分布。只读气体回放缓存，跨日接续，不补齐缺测。"""
import argparse
import json
from collections import defaultdict, Counter
from pathlib import Path
from anomaly_profile import quantiles
from gas_replay import DAY, Mask, raw_day, read, seconds, stamp


def update(samples, mask, prior, longest):
    for t, value in sorted(samples.items()):
        if value is None or mask.hits(t, t):
            prior = None
            continue
        if not prior or value != prior[2] or t - prior[1] > 90 or mask.hits(prior[1], t):
            prior = (t, t, value)
        else:
            prior = (prior[0], t, value)
        key = 'zero' if value == 0 else 'positive'
        longest[key] = max(longest[key], t - prior[0])
    return prior


def stable(root, db, end):
    points = {code: {'mine':mine, 'gas':gas} for mine,code,gas,*_ in read(root / f'{db}-points.tsv.gz')}
    excluded = defaultdict(list)
    for code,typ,a,b in read(root / f'{db}-events.tsv.gz'):
        if typ in ('004','005','006','007','008'):
            excluded[code].append((seconds(a),seconds(b)))
    masks = {code: Mask(excluded[code]) for code in points}
    prior, longest = {}, defaultdict(Counter)
    for day in range(end - 30*DAY, end, DAY):
        file = root / f'{db}-raw-{stamp(day)[:10]}.tsv.gz'
        data = raw_day(read(file),points,defaultdict(Counter),defaultdict(list))
        for code, raw in data.items():
            prior[code] = update(raw, masks[code], prior.get(code), longest[code])
    for gas in ('CH4','CO'):
        for state in ('zero','positive'):
            spans = [v[state]/3600 for code,v in longest.items() if points[code]['gas']==gas and state in v]
            print(db, gas, state, '样本数及小时分位', [round(x,2) if x is not None else None for x in quantiles(spans)],
                  '超过或达到 6/12/24/48h', [sum(t>=h for t in spans) for h in (6,12,24,48)])
    return {k:dict(v) for k,v in longest.items()}


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('dir',type=Path)
    cli.add_argument('--db',choices=['sg','tg','xj'],required=True)
    args=cli.parse_args()
    end=seconds((args.dir/'window.txt').read_text().strip())
    if args.dir.resolve().is_relative_to(Path(__file__).resolve().parents[1]):
        cli.error('数据目录须在仓库外')
    result=stable(args.dir,args.db,end)
    (args.dir/f'{args.db}-stable.json').write_text(json.dumps(result))
