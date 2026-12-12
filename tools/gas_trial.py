"""把同一窗口的三库离线初筛结果整理为平台可读的单矿试算批次。"""
import argparse
from datetime import date, timedelta
import json
import math
import os
from pathlib import Path
from gas_replay import MINES, UNRELIABLE, seconds, stamp


def package(report, db, end):
    dates = [(end - timedelta(days=i)).isoformat() for i in range(30, 0, -1)]
    if sorted(report['daily']) != dates:
        raise ValueError('缺少完整回放日期')
    points, results = {}, {}
    expected = {k: v for k, v in MINES.items() if k.startswith({'sg': '6', 'tg': '1', 'xj': '65'}[db])
                and (db != 'sg' or not k.startswith('65'))}
    for p in report['points']:
        sensor = p['code']
        if sensor in points or expected.get(sensor[:12]) != p['mine'] or p['gas'] not in ('CO','CH4'):
            raise ValueError('测点清单与库、矿或气体不符')
        points[sensor] = p
    for mine, name in expected.items():
        days = [report['daily'][d][name] for d in dates]
        size = sum(p['mine'] == name for p in points.values())
        if not size or any(d['points'] != size for d in days):
            raise ValueError('每日覆盖与测点清单不符')
        results[mine] = dict(mineCode=mine, start=dates[0], end=end.isoformat(), unreliable=name in UNRELIABLE,
                             rawDays=sum(bool(d.get('rawRows')) for d in days), statDays=sum(bool(d.get('statRows')) for d in days),
                             pairs=sum(d.get('rawPairs',0) for d in days), triples=sum(d.get('statTriples',0) for d in days),
                             windows=report['windows'][name].get('stepWindows',0), rows=[])
    for r in report['rows']:
        p = points[r['code']]
        if any(r[k] != v for k,v in p.items()) or r['time'][:10] not in dates:
            raise ValueError('候选记录与测点或时段不符')
        kind, gas, at = r['kind'], r['gas'], seconds(r['time'])
        threshold = 5 if gas == 'CO' else .05 if kind == 'C' else .2
        if kind == 'A':
            start, until, diff = at-r['gap'], at, r['delta']
            if not (0 < r['gap'] <= 90 and r['limit'] and r['value'] < r['limit']):
                raise ValueError('突升间隔或上限不符')
        elif kind == 'B':
            t = seconds(r['start'])
            start, until, diff = t-300, t+600, r['margin']
            if not t <= at < t + 300:
                raise ValueError('峰值时刻越段')
        elif kind == 'C':
            start, until, diff = at-21600, at+7200, r['margin']
            if r['following'] * r['delta'] <= 0 or diff != min(abs(r['following']),abs(r['delta'])):
                raise ValueError('持续变化方向不符')
        else:
            raise ValueError('未知试算类型')
        if not math.isfinite(diff) or diff < threshold or (diff == threshold) != r['equal']:
            raise ValueError('初筛边界不符')
        results[r['code'][:12]]['rows'].append(dict(sensorCode=r['code'], address=p['address'], gas=gas, kind=kind,
            time=r['time'], start=stamp(start), observed=stamp(until), before=r['before'], value=r['value'], after=r.get('after'),
            change=r['delta'] if kind!='B' else diff, margin=diff, threshold=threshold, equal=r['equal'], limit=p['limit'],
            original=r.get('original'), average=r.get('average'), configTime=p['asOf']))
    for batch in results.values():
        batch['rows'].sort(key=lambda r: (r['time'], r['sensorCode'], r['kind']), reverse=True)
    return list(results.values())


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('dir',type=Path)
    args = cli.parse_args()
    if args.dir.resolve().is_relative_to(Path(__file__).resolve().parents[1]):
        cli.error('试算文件须保存在仓库外')
    end = date.fromisoformat((args.dir/'window.txt').read_text().strip())
    batches=[]
    for db in ('sg','tg','xj'):
        path=args.dir/f'{db}-candidates-{end}.json'
        batches.extend(package(json.loads(path.read_text(encoding='utf8')),db,end))
    if {b['mineCode'] for b in batches} != set(MINES) or len(batches)!=len(MINES):
        raise ValueError('未覆盖全部矿井')
    out = args.dir/f'trial-{end}.json'
    tmp = out.with_suffix('.tmp')
    with tmp.open('x',encoding='utf8') as f:
        os.fchmod(f.fileno(),0o600)
        json.dump(batches,f,ensure_ascii=False,allow_nan=False)
    tmp.replace(out)
    print(end, len(batches), '矿', sum(len(b['rows']) for b in batches), '行')
