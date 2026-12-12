"""核查 GasReplayLiveTest 归档中环境甲烷、CO 的五分钟统计。只输出分矿汇总。"""
import argparse
from bisect import bisect_left
from collections import Counter, defaultdict
from pathlib import Path

from gas_replay import DAY, MINES, number, read, seconds, stamp


def readings(rows, points):
    by_code = defaultdict(dict)
    for code, when, status, value in rows:
        if code not in points:
            raise ValueError('原始记录缺少对应测点')
        at = seconds(when)
        v = number(value) if status.strip().isdigit() and int(status) == 0 else None
        values = by_code[code]
        values[at] = v if values.get(at, v) == v else None
    return {code: sorted((t, v) for t, v in values.items() if v is not None)
            for code, values in by_code.items()}


def compare(samples, start, lo, hi):
    left = bisect_left(samples, (start,))
    right = bisect_left(samples, (start + 300,))
    if left == right:
        return '无数'
    values = [v for _, v in samples[left:right]]
    low, high = min(values), max(values)
    if low < lo - 1e-6 or high > hi + 1e-6:
        return '超出'
    if low > lo + 1e-6 or high < hi - 1e-6:
        return '包含'
    return '相同'


def audit_day(rows, day, points, raw):
    totals, starts = defaultdict(Counter), defaultdict(dict)
    for code, start, end, low, avg, high, original, corrected in rows:
        t = seconds(start)
        if not day <= t < day + DAY:
            raise ValueError('统计起点与归档日期不符')
        mine = points[code]
        q = totals[mine]
        q['行'] += 1
        duration = seconds(end) - t if end else None
        lo, av, hi = map(number, (low, avg, high))
        peak = seconds(original) if original else None
        fixed = seconds(corrected) if corrected else None
        valid_span = duration is not None and 270 <= duration <= 330
        valid_values = None not in (lo, av, hi) and lo <= av <= hi
        q['段长异常'] += not valid_span
        q['数值异常'] += not valid_values
        q['缺峰时'] += peak is None
        q['原峰越段'] += peak is not None and not t <= peak < t + 300
        q['加百万秒'] += peak is not None and fixed == peak + 1_000_000
        q['不可用峰时'] += fixed is None
        effective = t - 300 if mine == '玉华' else t
        q['调整仍越段'] += fixed is not None and not effective <= fixed < effective + 300
        item = (duration, lo, av, hi, peak, fixed)
        group = starts[code]
        if t in group:
            q['多出行'] += 1
            if group[t] != item:
                group[t] = None
        else:
            group[t] = item
    for code, mine in points.items():
        q, group = totals[mine], starts[code]
        q['空格'] += 288 - len({(t - day) // 300 for t in group})
        q['无统计点日'] += not group
        for t, row in group.items():
            if row is None:
                q['冲突起点'] += 1
                continue
            duration, lo, av, hi, _, _ = row
            if duration is None or not 270 <= duration <= 330 or None in (lo, av, hi) or not lo <= av <= hi:
                q['无法核值'] += 1
                continue
            samples = raw.get(code, ())
            q[compare(samples, t, lo, hi)] += 1
            if mine == '玉华':
                q['前移' + compare(samples, t - 300, lo, hi)] += 1
    return totals


def audit(root, days):
    end = seconds((root / 'window.txt').read_text().strip())
    if end % DAY or not 1 <= days <= 30:
        raise ValueError('仅支持最后 1 到 30 个完整自然日')
    start = end - days * DAY
    totals = defaultdict(Counter)
    for db in ('tg', 'sg', 'xj'):
        points = {}
        for mine, code, gas, *_ in read(root / f'{db}-points.tsv.gz'):
            if code in points or not code.startswith(mine) or gas.lower() not in ('ch4', 'co'):
                raise ValueError('核查测点唯一性、矿和气体类型')
            points[code] = MINES[mine]
            totals[MINES[mine]]['点'] += 1
        if not points:
            raise ValueError('测点清单为空')
        tail = {}
        if '玉华' in points.values():
            kind = 'edge' if days == 30 else 'raw'
            prev = readings(read(root / f'{db}-{kind}-{stamp(start - DAY)[:10]}.tsv.gz'), points)
            tail = {c: s[bisect_left(s, (start - 300,)):] for c, s in prev.items() if points[c] == '玉华'}
        for day in range(start, end, DAY):
            date = stamp(day)[:10]
            raw = readings(read(root / f'{db}-raw-{date}.tsv.gz'), points)
            for code, samples in tail.items():
                raw[code] = samples + raw.get(code, [])
            for mine, q in audit_day(read(root / f'{db}-stats-{date}.tsv.gz'), day, points, raw).items():
                totals[mine].update(q)
            tail = {c: s[bisect_left(s, (day + DAY - 300,)):] for c, s in raw.items() if points[c] == '玉华'}
    if set(totals) != set(MINES.values()):
        raise ValueError('分矿清单不完整')
    print(stamp(start), '至', stamp(end), '不含结束时刻')
    columns = '点 行 空格 无统计点日 多出行 冲突起点 段长异常 数值异常 缺峰时 原峰越段 加百万秒 不可用峰时 调整仍越段 无法核值 相同 包含 超出 无数 前移相同 前移包含 前移超出 前移无数'.split()
    print('矿', *columns, sep='\t')
    for mine, q in totals.items():
        print(mine, *(q[k] if mine == '玉华' or not k.startswith('前移') else '-' for k in columns), sep='\t')


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('dir', type=Path)
    cli.add_argument('--days', type=int, default=30)
    args = cli.parse_args()
    audit(args.dir, args.days)
