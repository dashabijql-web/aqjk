"""只读汇总 YcbjLatency 的三库采样，覆盖时间和样本数分开判断。"""
import argparse
import csv
from datetime import datetime
import json
from pathlib import Path

DATABASES = ('sg', 'tg', 'xj')
HEADER = ['db', 'seen_db', 'elapsed_ms', 'phase', 'seconds_or_invalid_rows']


def distribution(values):
    ordered = sorted(values)
    return dict(n=len(values), negative=sum(v < 0 for v in values),
                min=min(values, default=None), max=max(values, default=None),
                p95=ordered[(95 * len(values) - 1) // 100] if values else None,
                over90=sum(v > 90 for v in values), over120=sum(v > 120 for v in values))


def observations(polls, clock, phase):
    # 用上一次该库的实际轮询时刻回看，同库时钟若未前进则不能界定该轮区间。
    values = [v for p in polls for v in p[3][phase]]
    previous = [v - gap for p, gap in zip(polls[1:], clock) if gap > 0 for v in p[3][phase]]
    return dict(**distribution(values), previousPollOver90=sum(v > 90 for v in previous),
                previousPollOver120=sum(v > 120 for v in previous),
                unbounded=len(values) - len(previous))


def report(lines):
    rows = csv.reader(lines, delimiter='\t')
    if next(rows, None) != HEADER:
        raise ValueError('采样表头不符')
    samples = {db: [] for db in DATABASES}
    pending = {'start': [], 'end': []}
    group = None
    rounds = 0
    for row in rows:
        db, stamp, elapsed, phase, value = row
        now = datetime.strptime(stamp, '%Y-%m-%d %H:%M:%S')
        elapsed, value = int(elapsed), int(value)
        if elapsed < 0 or db != DATABASES[rounds % 3] or group and group != (now, elapsed):
            raise ValueError(f'第 {rows.line_num} 行库序或采样批次不符')
        if phase in pending and samples[db]:
            group = now, elapsed
            pending[phase].append(value)
        elif phase == 'poll' and value >= 0:
            samples[db].append((now, elapsed, value, pending))
            rounds += 1
            group, pending = None, {'start': [], 'end': []}
        else:
            raise ValueError(f'第 {rows.line_num} 行基线、类型或异常行数不符')
    if group or not rounds or rounds % 3:
        raise ValueError('缺完整的三库轮次')
    result = {}
    for db, polls in samples.items():
        first, last = polls[0], polls[-1]
        gaps = [b[1] - a[1] for a, b in zip(polls, polls[1:])]
        clock = [int((b[0] - a[0]).total_seconds()) for a, b in zip(polls, polls[1:])]
        if any(g <= 0 for g in gaps):
            raise ValueError(f'{db} 重复或倒序采样')
        result[db] = dict(polls=len(polls), first=str(first[0]), last=str(last[0]),
                          elapsedMs=last[1] - first[1], maxGapMs=max(gaps, default=None),
                          dbSpanSeconds=int((last[0] - first[0]).total_seconds()),
                          maxDbGapSeconds=max(clock, default=None), nonAdvancingDbClock=sum(g <= 0 for g in clock),
                          invalidRowVisits=sum(p[2] for p in polls),
                          **{phase: observations(polls, clock, phase) for phase in pending})
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    with parser.parse_args().file.open(encoding='utf8', newline='') as source:
        print(json.dumps(report(source), indent=2, ensure_ascii=False))
