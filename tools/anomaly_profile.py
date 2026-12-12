"""按矿和有效测点统计 30 天分布。用于选复核线，不把未传和没发生混为一谈。"""
import argparse
from collections import Counter, defaultdict
from math import ceil
from pathlib import Path
from gas_replay import DAY, MINES, read, seconds


def quantiles(values):
    xs = sorted(values)
    return (len(xs), *(xs[ceil(len(xs) * n / 100) - 1] if xs else None for n in (50, 90, 95, 99, 100)))


def rolling(times, width):
    """每个起点后推 width 秒，右开。返回同一测点在窗口内最多报几次。"""
    left = best = 0
    times = sorted(set(times))
    for i, t in enumerate(times):
        while t - times[left] >= width:
            left += 1
        best = max(best, i - left + 1)
    return best


def profile(root, end):
    events = defaultdict(lambda: defaultdict(list))
    sensors, fan_stops = {}, Counter()
    ages = defaultdict(list)
    for key in ('tg', 'sg', 'xj'):
        for tag, mine, code, typ, *fields in read(root / f'{key}-distribution.tsv.gz'):
            if tag == 'sensor':
                kind, name, when, now = fields
                if (mine, code) in sensors or not code.startswith(mine):
                    raise ValueError('测点清单不唯一或跨矿')
                sensors[mine, code] = kind
                if when:
                    ages[MINES[mine]].append(seconds(now) - seconds(when))
                continue
            if (mine, code) not in sensors:
                raise ValueError('不存在于有效测点清单')
            start, _, _ = fields
            t = seconds(start)
            if not end - 30 * DAY <= t < end:
                raise ValueError('事件超出提取范围')
            kind = sensors[mine, code]
            if typ == '004':
                group = '断线'
            elif typ == '001':
                group = '超限' if code[16] in '03' else '开关量动作'
                if kind == 'FAN_LOCAL':
                    fan_stops[MINES[mine]] += 1
            else:
                raise ValueError('未知事件类型')
            events[group][mine, code].append(t)
    print('有效点数', len(sensors), '有时间', sum(map(len, ages.values())))
    print('以下分布为 样本数 / P50 / P90 / P95 / P99 / 最大')
    for name, age in ages.items():
        print(name, '快照延迟秒', quantiles(age), '超半小时', sum(s > 1800 for s in age), '未来时刻', sum(s < 0 for s in age))
    print('局扇 001 次数', dict(fan_stops))
    for name, group in events.items():
        for h in [1, 6, 24]:
            counts = [rolling(ts, h * 3600) for ts in group.values()]
            print(name, h, '小时内最多次数', quantiles(counts), '达到 3/5/10/20 次的测点',
                  [sum(c >= n for c in counts) for n in (3,5,10,20)])
        days = Counter((m, code, t // DAY) for (m, code), times in group.items() for t in set(times))
        print(name, '有记录的测点日', quantiles(days.values()), '总次数', sum(days.values()))


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('dir', type=Path)
    args = cli.parse_args()
    profile(args.dir, seconds((args.dir / 'window.txt').read_text().strip()))
