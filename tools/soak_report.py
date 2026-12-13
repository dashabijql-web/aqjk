"""只读 A9 分钟采样与后台日志。即使采样满时也要人工检查内存趋势和异常。"""
import argparse
import gzip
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


def screen_profile(samples):
    result = dict(n=len(samples), heapMiB=profile(samples, 'usedSize', 2**20),
                  nodes=profile(samples, 'nodes'), listeners=profile(samples, 'jsEventListeners'),
                  documents=profile(samples, 'documents'))
    for metric, name in [('totalSize', 'heapCapacityMiB'), ('embedderHeapUsedSize', 'embedderHeapMiB'),
                         ('backingStorageSize', 'backingStorageMiB')]:
        # 不用零补不存在的观测值，部分采样缺字段时整项留空。
        result[name] = (profile(samples, metric, 2**20)
                        if all(row.get(metric) is not None for row in samples) else None)
    return result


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
                screens={k: screen_profile(v) for k, v in grouped.items()})


DB_NAMES = {'新疆库': 'xj', '托管库': 'tg', '陕甘库': 'sg'}
LOG_TIME = re.compile(r'^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)?(?=\s)')
FAILURE = re.compile(r'(新疆库|托管库|陕甘库) (实时一轮|报警增量|报警全量(?:（[^）]+）)?|5 分钟统计|补 24 小时统计)失败')
SLOW = re.compile(r'(新疆库|托管库|陕甘库) 慢查询「([\u4e00-\u9fff0-9 ]{1,32})」(\d+) 毫秒')
STAGE_QUERY = {'实时一轮': '实时测点', '报警增量': '报警增量', '报警全量': '报警全量', '5 分钟统计': '5 分钟统计'}


REPLAY = re.compile(r'(新疆库|托管库|陕甘库) 停机补算完：([0-9: -]{19})～([0-9: -]{19})，读数 (\d+) 条、回放 (\d+) 步、补判出 (\d+) 条.*?用时 (\d+) 秒')
STATS_DONE = re.compile(r'(新疆库|托管库|陕甘库) 停机那段的 5 分钟统计补判完（到 ([0-9: -]{19})）')


# 只输出固定类别。保留重试、放弃和人工核查的区别，日志正文可能包含矿号或连接信息。
ISSUES = {
    '单矿登记': r'单矿补算登记失败',
    '单矿排队': r'单矿补算读取或排队失败',
    '单矿重试': r'单矿补算失败，保留任务',
    '单矿超窗': r'单矿补算超出矿报窗口',
    '单矿截短': r'单矿补算只回看最近',
    '停机截短': r'平台判定从 .+ 就停了，超过',
    '停机回放': r'停机补算(?:出错|没排上)',
    '停机放弃': r'停机补算连着 \d+ 次出错，放弃',
    '停机统计': r'(?:补判|取)停机那段的 5 分钟统计(?:出错|没排上)',
    '停机统计放弃': r'停机那段的 5 分钟统计连着 \d+ 次出错',
    '判定进度': r'记平台判定做到哪了失败',
    '实时判定': r'实时值判报警出错',
    '统计判定': r'统计判报警(?:查本机库)?出错',
    '标校查询': r'的标校起点失败',
    '判定对账': r'平台判出的报警对账出错',
    '曲线补取': r'补 24 小时统计(?:出错|没排上)',
    '分站取数': r'分站状态未载入',
    '本机写入': r'平台判出的这条写不进本机库',
}
MINE_DONE = re.compile(r'(新疆库|托管库|陕甘库) \S+ 单矿补传回放完成 ([0-9T:.-]+) 至 ([0-9T:.-]+)，日表 (\d+) 行')


def log_time(line):
    match = LOG_TIME.match(line)
    return match[0] if match else None


def backend(lines):
    samples, totals = [], defaultdict(lambda: [0, 0, 0, 0])
    groups = set()
    incidents, slow, pending = {}, {}, {}
    sql_failures, awaiting_clean = [], defaultdict(list)
    replayed, mine_replays, issues = [], [], {}
    error_lines = 0
    batch_time = None
    missing = 0
    for line in lines:
        if ' ERROR ' in line:
            error_lines += 1
        if 'DbCollector ' in line and '单矿补传回放完成' in line:
            finish = MINE_DONE.search(line)
            if not finish:
                raise ValueError('单矿回放记录不完整')
            mine_replays.append(dict(db=DB_NAMES[finish[1]], fromBeijing=finish[2], toBeijing=finish[3],
                                     rows=int(finish[4]), completedAt=log_time(line)))
        elif 'DbCollector ' in line and (failure := FAILURE.search(line)):
            db = DB_NAMES[failure[1]]
            stage = failure[2].split('（')[0]
            at = log_time(line)
            row = incidents.setdefault((db, stage), dict(db=db, stage=stage, count=0, first=at))
            row.update(count=row['count']+1, last=at, laterSuccessBatch=None)
            # 下一次汇总还覆盖失败前的成功 SQL。至少隔过这个批次才可作旁证。
            if stage in STAGE_QUERY:
                pending[db, STAGE_QUERY[stage]] = (len(samples)+2, row)
        elif 'DbCollector ' in line and (finish := REPLAY.search(line)):
            db, start, end, n, steps, events, elapsed = finish.groups()
            replayed.append(dict(db=DB_NAMES[db], fromBeijing=start, toBeijing=end, rows=int(n), steps=int(steps),
                                 events=int(events), seconds=int(elapsed), dailyAt=log_time(line), statsAt=None))
        elif 'DbCollector ' in line and (finish := STATS_DONE.search(line)):
            for event in reversed(replayed):
                if event['db'] == DB_NAMES[finish[1]] and event['toBeijing'] == finish[2] and event['statsAt'] is None:
                    event['statsAt'] = log_time(line)
                    break
        elif any(name in line for name in ('DbCollector ', 'OracleSource ', 'DerivedAlarmStore ')) and (
                ' WARN ' in line or ' ERROR ' in line):
            stage = next((name for name, pattern in ISSUES.items() if re.search(pattern, line)), None)
            if stage:
                db = next((key for name, key in DB_NAMES.items() if name+' ' in line), None)
                row = issues.setdefault((db, stage), dict(db=db, stage=stage, first=log_time(line), count=0))
                row.update(last=log_time(line), count=row['count']+1)
        elif 'OracleDb ' in line and ' 慢查询「' in line:
            found = SLOW.search(line)
            if not found:
                raise ValueError('慢查询日志不完整或标签异常')
            db, label, ms = DB_NAMES[found[1]], found[2], int(found[3])
            at = log_time(line)
            row = slow.setdefault((db, label), dict(db=db, query=label, count=0, first=at, maxMs=0))
            row.update(count=row['count']+1, last=at, maxMs=max(ms, row['maxMs']))
        elif ' A9 JVM ' in line:
            batch_time = log_time(line)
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
            key = db, query
            if errors or key in awaiting_clean:
                batch = dict(at=batch_time, uptimeMs=samples[-1]['elapsed'], count=count, errors=errors,
                             avgMs=avg/1000, maxMs=peak/1000)
                if errors:
                    failure = dict(db=db, query=query, batch=batch, nextCleanBatch=None)
                    sql_failures.append(failure)
                    awaiting_clean[key].append(failure)
                else:
                    for failure in awaiting_clean.pop(key):
                        failure['nextCleanBatch'] = batch
            if (db, query) in pending:
                after, failure_row = pending[db, query]
                if len(samples) >= after and errors == 0 and batch_time:
                    failure_row['laterSuccessBatch'] = batch_time
                    del pending[db, query]
            row = totals[db, query]
            row[0] += count
            row[1] += errors
            row[2] += count * avg
            row[3] = max(row[3], peak)
    stats = span([r['elapsed'] for r in samples])
    if {k[0] for k in groups} != {'sg', 'tg', 'xj'}:
        missing += 1
    covered = (stats['elapsedMs'] >= DAY and samples[0]['elapsed'] <= 360000 and stats['maxGapMs'] <= 360000 and not missing)
    sql_errors = sum(v[1] for v in totals.values())
    collector_errors = sum(v['count'] for v in incidents.values())
    return dict(**stats, covered24h=covered, startMs=samples[0]['start'], incompleteBatches=missing,
                errors=sql_errors, sqlErrors=sql_errors, sqlFailureBatches=sql_failures, collectorErrors=collector_errors,
                hasErrors=bool(sql_errors or collector_errors or issues or error_lines),
                errorLogLines=error_lines, processingIssues=list(issues.values()), completedMineReplays=mine_replays,
                completedReplays=replayed, collectorFailures=[incidents[k] for k in sorted(incidents)],
                slowTransactions=sum(v['count'] for v in slow.values()), slowQueries=[slow[k] for k in sorted(slow)],
                heapMiB=profile(samples, 'heap', 2**20), committedMiB=profile(samples, 'committed', 2**20),
                nonHeapMiB=profile(samples, 'nonheap', 2**20), maxHeapMiB=samples[-1]['limit']/2**20,
                queries=[dict(db=db, query=query, count=n, errors=e, avgMs=round(t/n/1000, 3), maxMs=m/1000)
                         for (db, query), (n, e, t, m) in sorted(totals.items())])


def log_lines(paths):
    """按指定顺序逐行读取轮转归档和当前文件，保留横跨文件的同一批次。"""
    for path in paths:
        reader = gzip.open if path.suffix == '.gz' else open
        with reader(path, 'rt', encoding='utf8') as stream:
            yield from stream


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('kind', choices=('browser', 'backend'))
    cli.add_argument('paths', type=Path, nargs='+', help='后端按时间从旧到新，可含 .gz。浏览器只传一份。')
    args = cli.parse_args()
    if args.kind == 'browser' and len(args.paths) != 1:
        cli.error('浏览器只接受单次观测文件')
    result = (browser if args.kind == 'browser' else backend)(log_lines(args.paths))
    print(json.dumps(result, ensure_ascii=False, indent=2))
