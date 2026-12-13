"""只读比对 A7 计划时刻、已登记的完成时间及每轮最后一次核对结果。"""
import argparse
from datetime import datetime, timedelta
import json
from pathlib import Path
import re

MINUTE = '%Y-%m-%d %H:%M'
SLOTS = ('00:08', '10:00', '16:00', '22:30')
SUMMARY = re.compile(r'^A 档 (\d+) 项不一致、B 档 (\d+) 项不一致$', re.M)
SECTIONS = ('A 档 · 接口自身闭环', 'A 档 · 平台判的', 'A 档 · 计数', 'A 档 · 测点数、7 类总数',
            'B 档 · 进行中', 'B 档 · 此刻甲烷 / CO 最高值', 'A 档 · 最近结束')


def result(path):
    # 只在完整结束行可见后解析正文，避免恰好读到半个 UTF-8 字符。
    data = path.read_bytes()
    start = datetime.strptime(path.stem, '%Y%m%d-%H%M')
    info = dict(file=path.name, start=start.strftime(MINUTE), status='incomplete')
    if not data.endswith(b'\n'):
        return info
    text = data.decode('utf8')
    code = re.search(r'^退出码 (\d+)\n?\Z', text, re.M)
    if not code:
        return info
    info['exit'] = int(code[1])
    if not text.startswith('北京时间 ' + info['start'] + ':'):
        info['status'] = 'wrongTimestamp'
        return info
    before, retry, final = text.rpartition('第一遍退出码 ')
    if retry:
        info['firstExit'] = int(before_code[1]) if (before_code := re.match(r'(\d+)，', final)) else None
        info['firstDifferences'] = [[int(a), int(b)] for a, b in SUMMARY.findall(before)]
    matches = SUMMARY.findall(final)
    if len(matches) != 1:
        info['status'] = 'missingSummary'
        return info
    a, b = map(int, matches[0])
    info.update(a=a, b=b)
    clocks = re.search(r'^接口 updateTime = (.+?)，各库 dataTime = \{(.*)\}$', final, re.M)
    dbs = re.findall(r'(\w+)=\d{4}-\d\d-\d\d \d\d:\d\d:\d\d', clocks[2]) if clocks else []
    if info['exit'] != int(bool(a or b)):
        info['status'] = 'exitMismatch'
    elif a or b:
        info['status'] = 'differences'
    elif sorted(dbs) != ['sg', 'tg', 'xj'] or '!!' in final or any('\n== ' + s not in final for s in SECTIONS):
        info['status'] = 'checkCoverage'
    else:
        info['status'] = 'zero'
    return info


def schedule(start):
    if start.strftime('%H:%M') not in SLOTS:
        raise ValueError('首轮须为计划中的北京时间')
    first = SLOTS.index(start.strftime('%H:%M'))
    return [f'{(start + timedelta(days=i // 4)):%Y-%m-%d} {SLOTS[i % 4]}' for i in range(first, first + 12)]


def report(directory, start):
    # 先读进度。进度是结束分钟，文件是开始分钟，跨分钟、两分钟后重试都不能用文件名直接等值匹配。
    progress = (directory / '进度.txt').read_text(encoding='utf8').splitlines()
    results = [result(p) for p in sorted(directory.glob('????????-????.txt')) if re.fullmatch(r'\d{8}-\d{4}', p.stem)]
    expected = schedule(start)
    rounds, used, previous = [], set(), ''
    for line in progress:
        match = re.fullmatch(r'(\d{4}-\d\d-\d\d \d\d:\d\d) 退出码 ([01])', line)
        if not match or match[1] <= previous:
            raise ValueError('进度格式、时间顺序或唯一性异常，请核对原文件')
        end, code = match[1], int(match[2])
        end_time = datetime.strptime(end, MINUTE)
        candidates = [r for r in results if previous < r['start'] <= end]
        row = dict(end=end, exit=code, status='unmatched')
        # 同一间隔可能有试跑或断网失败，按结束前最近一次判断，冲突不回退到旧结果。
        if candidates and 'exit' in candidates[-1]:
            r = candidates[-1]
            used.add(r['file'])
            row = dict(r, end=end)
            # 文件没有准确结束时刻。长时差需要人工确认，不能把早先试跑当作缺失的正式记录。
            if end_time - datetime.strptime(r['start'], MINUTE) > timedelta(minutes=5):
                row['status'] = 'checkTiming'
            elif code != r['exit']:
                row.update(status='progressMismatch', progressExit=code)
        rounds.append(row)
        previous = end
    starts = [r.get('start') for r in rounds]
    missing = [s for s in expected if s not in starts]
    return dict(registered=len(rounds), zero=sum(r['status'] == 'zero' for r in rounds),
                exactSchedule=starts == expected, missingSlots=missing,
                offSchedule=[s for s in starts if s and s not in expected],
                rounds=rounds, unregistered=[r for r in results if r['file'] not in used])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--first', required=True, help='首个计划时刻，按北京时间 YYYY-MM-DD HH:MM')
    args = parser.parse_args()
    print(json.dumps(report(args.directory, datetime.strptime(args.first, MINUTE)), ensure_ascii=False, indent=2))
