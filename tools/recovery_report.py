"""按矿和文件名时间汇总补传批次。只读现场提供的解析日志，不输出原文。"""
import argparse
from datetime import datetime, timedelta
from collections import Counter
import json
from pathlib import Path
import re

TYPES = ('YCBJ', 'CDSS', 'TJSJ')
LABEL = {'测点异常报警': 'YCBJ', '测点实时数据': 'CDSS', '测点统计数据': 'TJSJ'}
TIME = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d,\d{3})\s+(INFO|DEBUG|ERROR)\s+')
FETCH = re.compile(r'------(\d{12})------获取\[([^\]]+)\]文件\d+[：:]')
FILE = re.compile(r'(?<!\d)(\d{12})_(YCBJ|CDSS|TJSJ)_(\d{14})\.txt\b', re.ASCII)
# 三类解析服务的错误行将文件名和异常/读数直接拼接，.txt 后未必有分隔符。
ERROR_FILE = re.compile(r'(?:处理Sql错误|更新测点基础信息数据出错-测点值)[：:](\d{12})_(YCBJ|CDSS|TJSJ)_(\d{14})\.txt', re.ASCII)


def summarize(lines, mine, start, end, recovered):
    if not re.fullmatch('[0-9]{12}', mine) or start >= end or recovered < start:
        raise ValueError('请核对矿编码、文件名时段及恢复时间')
    deadline = recovered + timedelta(minutes=5)
    seen = {k: [] for k in TYPES}
    finished, errors = Counter(), Counter()
    invalid = 0
    for line in lines:
        if mine not in line:
            continue
        fetch = FETCH.search(line)
        ts = TIME.match(line)
        file = ERROR_FILE.search(line) if ts and ts[2] == 'ERROR' else None
        file = file or FILE.search(line)
        if not file:
            if fetch and fetch[1] == mine and fetch[2] in LABEL:
                invalid += 1
            continue
        if file[1] != mine:
            if fetch and fetch[1] == mine:
                invalid += 1
            continue
        kind, stamp = file[2], file[3]
        try:
            file_time = datetime.strptime(stamp, '%Y%m%d%H%M%S')
            if not start <= file_time < end:
                continue
            if not ts:
                invalid += 1
                continue
            at = datetime.strptime(ts[1], '%Y-%m-%d %H:%M:%S,%f')
        except ValueError:
            invalid += 1
            continue
        if ts[2] == 'ERROR':
            errors[kind] += 1
        elif ts[2] == 'DEBUG' and '处理结束，删除文件' in line:
            finished[kind] += 1
        elif fetch:
            if fetch[1] != mine or LABEL.get(fetch[2]) != kind:
                invalid += 1
                continue
            seen[kind].append((at, stamp))
    out = {}
    for kind, items in seen.items():
        items.sort()
        first = {}
        for at, stamp in items:
            first.setdefault(stamp, at)
        last_first = max(first.values(), default=None)
        out[kind] = dict(uniqueFiles=len(first), grabs=len(items),
                         lastFirstGrab=last_first.isoformat() if last_first else None,
                         lastFirstGrabOffsetSeconds=(last_first - recovered).total_seconds() if last_first else None,
                         firstSeenAtOrAfterFiveMinutes=sum(t >= deadline for t in first.values()),
                         firstGrab=items[0][0].isoformat() if items else None,
                         lastGrab=items[-1][0].isoformat() if items else None,
                         grabsAtOrAfterFiveMinutes=sum(t >= deadline for t, _ in items),
                         debugFinishes=finished[kind], fileErrors=errors[kind])
    observed = sorted((time, kind) for kind, items in seen.items() for time, _ in items)
    return dict(files=out, malformed=invalid, missingTypes=[k for k,v in seen.items() if not v],
                firstGrabsByTime=[sorted(k for k in seen if seen[k] and seen[k][0][0] == t)
                                  for t in sorted({v[0][0] for v in seen.values() if v})],
                grabSpanSeconds=(observed[-1][0]-observed[0][0]).total_seconds() if observed else None,
                note='仅文件抓取时刻。缺日志、重试、分批处理或文件名时钟偏差都会影响结果，不能证明入库齐全。')


def lines_from(paths, encoding):
    for path in paths:
        with path.open(encoding=encoding) as stream:
            yield from stream


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('mine')
    for name in ('start', 'end', 'recovered'):
        cli.add_argument(name, type=lambda value: datetime.strptime(value, '%Y-%m-%dT%H:%M:%S'))
    cli.add_argument('logs', nargs='+', type=Path)
    cli.add_argument('--encoding', choices=['utf-8-sig', 'gb18030'], default='utf-8-sig')
    args = cli.parse_args()
    result = summarize(lines_from(args.logs, args.encoding), args.mine, args.start, args.end, args.recovered)
    print(json.dumps(result, ensure_ascii=False, indent=2))
