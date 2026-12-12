"""只读 A9 分钟采样与后台日志。即使采样满时也要人工检查内存趋势和异常。"""
import argparse
from collections import defaultdict
from datetime import datetime
import json
from pathlib import Path
import re

HOUR = 3600000
DAY = 24 * HOUR
TOUR = ('单矿', '测点', '历史', '首页', '明细', '统计', '高频曲线', '返回统计', '首页')
FULL = TOUR + ('复核入口', '异常复核', '局扇曲线', '返回复核', '突变试算', '统计尖峰', '试算曲线', '首页', '简报', '首页')
JVM = re.compile(r'A9 JVM startMs=(\d+) uptimeMs=(\d+) heapBytes=(\d+) committedBytes=(\d+) maxBytes=(\d+) nonHeapBytes=(\d+)')
SQL = re.compile(r'A9 SQL db=(\w+) query=(.+?) count=(\d+) errors=(\d+) avgUs=(\d+) maxUs=(\d+)')


def profile(samples, metric, scale=1):
    """按起跑时刻分小时，hourlyLow 中序号小于 fullHours 的才是完整小时。"""
    buckets = defaultdict(list)
    for row in samples:
        buckets[row['elapsed'] // HOUR].append(row[metric])
    values = [r[metric] for r in samples]
    return dict(low=round(min(values) / scale, 2), high=round(max(values) / scale, 2),
                last=round(values[-1] / scale, 2),
                hourlyLow={str(h): round(min(v) / scale, 2) for h, v in buckets.items()})


def span(times):
    gaps = [b - a for a, b in zip([0] + times, times)]
    if not times or min(gaps) < 0 or 0 in gaps[1:]:
        raise ValueError('采样为空、次序颠倒或重复')
    return dict(samples=len(times), elapsedMs=times[-1], fullHours=times[-1] // HOUR, maxGapMs=max(gaps))


def browser(lines):
    rows = [json.loads(line) for line in lines if line.strip()]
    if not rows or rows[0]['event'] != 'start':
        raise ValueError('浏览器缺启动记录')
    info = rows[0]
    ended = rows[-1]['event'] == 'end'
    samples = rows[1:-1] if ended else rows[1:]
    if any(r['event'] != 'sample' for r in samples):
        raise ValueError('浏览器观测中断或混有其他运行')
    stats = span([r['elapsed'] for r in samples])
    origin = datetime.fromisoformat(info['at'].replace('Z', '+00:00'))
    wall = [round((datetime.fromisoformat(r['at'].replace('Z', '+00:00')) - origin).total_seconds()*1000) for r in samples]
    wall_stats = span(wall)
    grouped = defaultdict(list)
    sequence = {'dev-mock-drill': TOUR, 'dev-mock-full': FULL, 'dev-mock-home': ('首页',)}.get(info['mode'])
    if not sequence:
        raise ValueError('未知浏览器观测模式')
    for i, row in enumerate(samples):
        name = row.get('screen', '首页')
        if name != sequence[i % len(sequence)]:
            raise ValueError('页面轮换次序不符')
        grouped[name].append(row)
    errors = max(r['errors'] for r in rows[1:])
    unchanged = max(r['unchanged'] for r in rows[1:])
    max_gap = max(stats['maxGapMs'], wall_stats['maxGapMs'], rows[-1]['maxInterval'])
    covered = (ended and stats['elapsedMs'] >= info['duration'] >= DAY and wall[-1] >= DAY
               and max_gap <= 90000 and abs(stats['elapsedMs'] - wall[-1]) < 5000)
    return dict(**stats, mode=info['mode'], revision=info['revision'], channel=info['channel'], version=info['version'],
                ended=ended, covered24h=covered, maxObservedGapMs=max_gap, errors=errors, unchanged=unchanged,
                screens={k: dict(n=len(v), heapMiB=profile(v, 'usedSize', 2**20), nodes=profile(v, 'nodes'),
                                 listeners=profile(v, 'jsEventListeners'), documents=profile(v, 'documents'))
                         for k, v in grouped.items()})


def backend(lines):
    samples, totals = [], defaultdict(lambda: [0, 0, 0, 0])
    groups = set()
    missing = 0
    for line in lines:
        if ' A9 JVM ' in line:
            match = JVM.search(line)
            if not match:
                raise ValueError('JVM 日志不完整')
            start, uptime, heap, committed, limit, nonheap = map(int, match.groups())
            if samples and samples[0]['start'] != start:
                raise ValueError('JVM 重启，不能拼接统计')
            if samples and {k[0] for k in groups} != {'sg', 'tg', 'xj'}:
                missing += 1
            groups.clear()
            samples.append(dict(start=start, elapsed=uptime, heap=heap, committed=committed, limit=limit, nonheap=nonheap))
        elif ' A9 SQL ' in line:
            match = SQL.search(line)
            if not match or not samples:
                raise ValueError('SQL 缺少完整采样批次')
            db, query, *fields = match.groups()
            count, errors, avg, peak = map(int, fields)
            if not count or errors > count or avg > peak or (db, query) in groups:
                raise ValueError('查询统计重复或数值异常')
            groups.add((db, query))
            row = totals[db, query]
            row[0] += count
            row[1] += errors
            row[2] += count * avg
            row[3] = max(row[3], peak)
    stats = span([r['elapsed'] for r in samples])
    if {k[0] for k in groups} != {'sg', 'tg', 'xj'}:
        missing += 1
    covered = (stats['elapsedMs'] >= DAY and samples[0]['elapsed'] <= 360000 and stats['maxGapMs'] <= 360000 and not missing)
    return dict(**stats, covered24h=covered, startMs=samples[0]['start'], incompleteBatches=missing,
                errors=sum(v[1] for v in totals.values()), heapMiB=profile(samples, 'heap', 2**20),
                nonHeapMiB=profile(samples, 'nonheap', 2**20), maxHeapMiB=samples[-1]['limit']/2**20,
                queries=[dict(db=db, query=query, count=n, errors=e, avgMs=round(t/n/1000, 3), maxMs=m/1000)
                         for (db, query), (n, e, t, m) in sorted(totals.items())])


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('kind', choices=('browser', 'backend'))
    cli.add_argument('path', type=Path)
    args = cli.parse_args()
    with args.path.open(encoding='utf8') as stream:
        result = (browser if args.kind == 'browser' else backend)(stream)
    print(json.dumps(result, ensure_ascii=False, indent=2))
