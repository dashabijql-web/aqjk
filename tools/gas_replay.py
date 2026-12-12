"""F0 离线初筛。只读 GasReplayLiveTest 的压缩文件，不接生产报警。时间均为北京时间。"""
import argparse
import gzip
import json
import math
from bisect import bisect_right
from collections import Counter, defaultdict
from datetime import datetime, timedelta
from pathlib import Path

EPOCH = datetime(2000, 1, 1)
DAY = 86400
PAD = 15 * 60
MINES = {'652201028630': '哈密能源', '652923021494': '天山俄矿', '652923021507': '夏阔坦',
         '654226009814': '赛尔六矿', '654226019550': '红山能源', '610301006605': '郭家河',
         '620823009201': '新安', '620823009202': '百贯沟', '620823009203': '张双楼',
         '110201801000': '森泰', '141026014453': '玉华'}
UNRELIABLE = {'郭家河', '新安', '张双楼'}


def seconds(s):
    return int((datetime.fromisoformat(s) - EPOCH).total_seconds())


def stamp(t):
    return str(EPOCH + timedelta(seconds=t))


def number(s):
    try:
        v = float(s)
        if math.isfinite(v) and v >= 0:
            return v
    except (TypeError, ValueError):
        pass
    return None


def read(path):
    with gzip.open(path, 'rt', encoding='utf8') as f:
        for line in f:
            yield line.rstrip('\n').split('\t')


class Mask:
    """两端包含。把报警事件及原始状态位中的标校、故障影响区合并。"""
    def __init__(self, pairs):
        self.starts, self.ends = [], []
        for a, b in sorted(pairs):
            if self.ends and a <= self.ends[-1] + 1:
                self.ends[-1] = max(b, self.ends[-1])
            else:
                self.starts.append(a)
                self.ends.append(b)

    def hits(self, a, b):
        i = bisect_right(self.starts, b) - 1
        return i >= 0 and self.ends[i] >= a


def store(by_time, t, value, counts, source):
    if t in by_time:
        counts[source + 'Repeat'] += 1
        if by_time[t] != value:
            counts[source + 'Conflicts'] += 1
            value = None
    by_time[t] = value


def raw_day(rows, points, quality, blocks):
    samples = defaultdict(dict)
    for code, when, status, value in rows:
        p = points[code]
        q = quality[p['mine']]
        q['rawRows'] += 1
        t = seconds(when)
        state = int(status) if status.strip().isdigit() else None
        if state is not None and state & 252:
            blocks[code].append((t - PAD, t + PAD))
        v = number(value) if state == 0 else None
        store(samples[code], t, v, q, 'raw')
    return samples


def stat_day(rows, points, quality):
    samples = defaultdict(dict)
    for code, start, end, low, avg, high, original, corrected in rows:
        mine = points[code]['mine']
        q = quality[mine]
        q['statRows'] += 1
        t = seconds(start)
        shift = 300 if mine == '玉华' else 0
        lo, av, hi = map(number, (low, avg, high))
        peak = seconds(corrected) if corrected else None
        item = None
        if (end and 270 <= seconds(end) - t <= 330 and peak is not None
                and t - shift <= peak < t - shift + 300 and None not in (lo, av, hi) and lo <= av <= hi):
            item = (av, hi, peak, original)
            if original != corrected:
                q['shiftedPeaks'] += 1
        else:
            q['invalidStats'] += 1
        store(samples[code], t - shift, item, q, 'stat')
    return samples


def record(p, kind, t, baseline, value, **extra):
    return {**p, 'kind': kind, 'time': stamp(t), 'before': round(baseline, 6), 'value': round(value, 6),
            'delta': round(value - baseline, 6), **extra}


def jumps(p, samples, mask, start, end, hist, q):
    prior = None
    limit = p['limit']
    threshold = 0.2 if p['gas'] == 'CH4' else 5
    for t, v in sorted(samples.items()):
        if v is None or mask.hits(t, t):
            prior = None
            continue
        if start <= t < end:
            q['validRaw'] += 1
            if prior and t - prior[0] <= 90 and not mask.hits(prior[0], t):
                diff = round(v - prior[1], 6)
                hist[abs(diff)] += 1
                q['rawPairs'] += 1
                if diff >= threshold and limit and v < limit:
                    yield record(p, 'A', t, prior[1], v, gap=t - prior[0], equal=diff == threshold)
        prior = t, v


def peaks(p, samples, mask, start, end, q):
    threshold = 0.2 if p['gas'] == 'CH4' else 5
    seq = sorted(samples.items())
    for (a, left), (b, mid), (c, right) in zip(seq, seq[1:], seq[2:]):
        if not (left and mid and right and 270 <= b - a <= 330 and 270 <= c - b <= 330):
            continue
        avg, value, t, original = mid
        if not start <= t < end or mask.hits(a, c + 299):
            continue
        q['statTriples'] += 1
        diff = round(value - max(left[0], right[0]), 6)
        if diff >= threshold and value > max(left[1], right[1]):
            yield record(p, 'B', t, left[0], value, after=right[0], start=stamp(b), average=avg,
                         margin=diff, original=original, equal=diff == threshold)


def hours(samples, mask):
    """同秒去重后先求分钟均值，按实有分钟等权。故障、标校及显著断档所在小时舍弃。"""
    minutes = defaultdict(list)
    bad = set()
    for t, v in samples.items():
        if v is None:
            bad.add(t // 3600)
        else:
            minutes[t // 60].append(v)
    hourly = defaultdict(list)
    for minute, values in sorted(minutes.items()):
        hourly[minute // 60].append((minute % 60, sum(values) / len(values)))
    for h, seq in hourly.items():
        if h in bad or len(seq) < 45 or mask.hits(h * 3600, h * 3600 + 3599):
            continue
        if seq[0][0] > 2 or seq[-1][0] < 57 or any(b[0] - a[0] > 5 for a, b in zip(seq, seq[1:])):
            continue
        yield h, sum(v for _, v in seq) / len(seq)


def steps(p, hourly, q, start, end):
    threshold = 0.05 if p['gas'] == 'CH4' else 5
    run = None
    for h in sorted(hourly):
        if not start <= h * 3600 < end or not all(k in hourly for k in range(h - 6, h + 2)):
            continue
        q['stepWindows'] += 1
        base = sum(hourly[k] for k in range(h - 6, h)) / 6
        first, second = hourly[h], hourly[h + 1]
        delta = round(first - base, 6)
        following = round(second - base, 6)
        if abs(delta) < threshold or following * (1 if delta > 0 else -1) < threshold:
            continue
        # 不能拿已分别舍入的展示值反推临界命中，两个小时都要过线。
        margin = min(abs(delta), abs(following))
        row = record(p, 'C', h * 3600, base, first, after=round(second, 6),
                     following=following, margin=margin, equal=margin == threshold)
        if run and (run[0] + 1 != h or run[1]['delta'] * delta < 0):
            yield run[1]
            run = None
        run = (h, row if not run or abs(delta) > abs(run[1]['delta']) else run[1])
    if run:
        yield run[1]


def percentile(hist):
    n = sum(hist.values())
    target = math.ceil(n * .95)
    for diff, count in sorted(hist.items()):
        target -= count
        if target <= 0:
            return diff


def replay(root, key, start, end):
    points, exclusions, daily = {}, defaultdict(list), {}
    for mine, code, gas, name, limit, unit, now in read(root / f'{key}-points.tsv.gz'):
        if code in points or not code.startswith(mine) or unit.lower() not in {'ch4': {'%ch4', '%'}, 'co': {'ppm'}}[gas.lower()]:
            raise ValueError(f'请核实测点唯一性、矿和单位 {mine} {code} {unit}')
        points[code] = dict(mine=MINES[mine], code=code, gas=gas, address=name, limit=number(limit) or None,
                            unit=unit, asOf=now, unreliable=MINES[mine] in UNRELIABLE)
    if not points:
        raise ValueError('没有测点清单')
    for code, typ, a, b in read(root / f'{key}-events.tsv.gz'):
        if typ in {'004', '005', '006', '007', '008'}:
            exclusions[code].append((seconds(a) - PAD, seconds(b) + PAD))
    # 只保留前后足以跨日衔接的读数。原始状态位的 15 分钟余量也跨日。
    results, histories, hourly = [], defaultdict(Counter), defaultdict(dict)
    tail, stat_tail = {}, {}
    def load(t):
        day = stamp(t)[:10]
        q = defaultdict(Counter)
        blocks = defaultdict(list)
        kind = 'raw' if start <= t < end else 'edge'
        raw = raw_day(read(root / f'{key}-{kind}-{day}.tsv.gz'), points, q, blocks)
        stats = stat_day(read(root / f'{key}-stats-{day}.tsv.gz'), points, q)
        return raw, stats, q, blocks
    raw, stats, _, prev_blocks = load(start - DAY)
    current = load(start)
    for code in points:
        mask = Mask(exclusions[code] + prev_blocks.get(code, []) + current[3].get(code, []))
        hourly[code].update(hours(raw.get(code, {}), mask))
        tail[code] = {k: v for k, v in raw.get(code, {}).items() if k >= start - 90}
        stat_tail[code] = {k: v for k, v in stats.get(code, {}).items() if k >= start - 900}
    for t in range(start, end, DAY):
        raw, stats, quality, blocks = current
        current = load(t + DAY)
        _, next_stats, _, next_blocks = current
        for code, p in points.items():
            q = quality[p['mine']]
            q['points'] += 1
            r, s = raw.get(code, {}), stats.get(code, {})
            q['rawPoints'] += bool(r)
            q['statPoints'] += bool(s)
            q['uniqueRaw'] += len(r)
            q['uniqueStats'] += len(s)
            mask = Mask(exclusions[code] + prev_blocks.get(code, []) + blocks.get(code, []) + next_blocks.get(code, []))
            results.extend(jumps(p, tail[code] | r, mask, t, t + DAY, histories[code], q))
            hourly[code].update(hours(r, mask))
            head = {k: v for k, v in next_stats.get(code, {}).items() if k < t + DAY + 900}
            results.extend(peaks(p, stat_tail[code] | s | head, mask, t, t + DAY, q))
            tail[code] = {k: v for k, v in r.items() if k >= t + DAY - 90}
            stat_tail[code] = {k: v for k, v in s.items() if k >= t + DAY - 900}
        daily[stamp(t)[:10]] = quality
        prev_blocks = blocks
    windows = defaultdict(Counter)
    for code, p in points.items():
        mask = Mask(exclusions[code] + prev_blocks.get(code, []) + current[3].get(code, []))
        hourly[code].update(hours(current[0].get(code, {}), mask))
        results.extend(steps(p, hourly[code], windows[p['mine']], start, end))
    for row in results:
        if row['kind'] == 'A':
            row['p95'] = percentile(histories[row['code']])
            row['pairs'] = sum(histories[row['code']].values())
    return dict(rows=results, daily=daily, windows=windows, points=list(points.values()))


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('dir', type=Path)
    cli.add_argument('end', help='结束日，不含当日，例如 2026-12-13')
    cli.add_argument('--db', choices=['tg', 'sg', 'xj'], required=True)
    args = cli.parse_args()
    end = seconds(args.end)
    if end % DAY or args.dir.resolve().is_relative_to(Path(__file__).resolve().parents[1]):
        cli.error('按自然日回放，数据目录须在仓库外')
    if (args.dir / 'window.txt').read_text().strip() != args.end:
        cli.error('缓存窗口与结束日不符')
    report = replay(args.dir, args.db, end - 30 * DAY, end)
    target = args.dir / f'{args.db}-candidates-{args.end}.json'
    tmp = target.with_suffix('.tmp')
    tmp.write_text(json.dumps(report, ensure_ascii=False, allow_nan=False), encoding='utf8')
    tmp.replace(target)
    print(args.db, len(report['points']), Counter(r['kind'] for r in report['rows']))
