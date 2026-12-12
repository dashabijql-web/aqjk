"""同一矿井、同一地点的局扇矿报与甲烷读数对照。仅做离线核对，地址匹配不能代替矿方确认。"""
import argparse
import json
import re
import unicodedata
from bisect import bisect_left
from collections import Counter, defaultdict
from pathlib import Path
from statistics import median
from anomaly_profile import quantiles
from gas_replay import DAY, MINES, Mask, PAD, raw_day, read, seconds, stamp


def place(address):
    name = unicodedata.normalize('NFKC', address).upper()
    return re.sub(r'掘进工作面|掘进面|掘面|[\s\-：:]', '', name)


def candidate(fan, ch4):
    # 保留运输/材料/进风/回风及方向、标高，编号吻合本身不足以建立候选关系。
    prefix = re.split(r'局部|局扇|局通|[主备副]风机|风机[主备副]扇', place(fan), maxsplit=1)[0]
    prefix = re.sub(r'[主备副]$', '', prefix)
    if len(prefix) < 4 or not re.search(r'[\u4e00-\u9fff]{2}', prefix):
        return False
    name = place(ch4)
    return name.startswith(prefix) and bool(re.fullmatch(
        r'(?:迎头|回风流?|工作面)?(?:激光|高低浓)?(?:甲烷|瓦斯)?(?:传感器)?(?:T[12])?(?:甲烷|瓦斯)?', name[len(prefix):]))


def compare(samples, mask, at):
    """以矿报开始时刻为界，两侧各五分钟，每侧至少四个有读数的相对分钟。"""
    ts, values = samples
    a, b = at - 300, at + 300
    if mask.hits(a, b-1):
        return None
    keys = ts[bisect_left(ts, a):bisect_left(ts, b)]
    if not keys or keys[0] > a + 90 or keys[-1] < b - 90 or any(y-x > 90 for x,y in zip(keys, keys[1:])):
        return None
    mins = defaultdict(list)
    for t in keys:
        if values[t] is None:
            return None
        mins[(t-at)//60].append(values[t])
    before = [median(v) for k,v in mins.items() if k<0]
    after = [median(v) for k,v in mins.items() if k>=0]
    if min(len(before),len(after)) < 4:
        return None
    return [round(median(before), 6), round(median(after), 6), round(median(after)-median(before), 6)]


def read_links(root, db):
    sensors, starts = {}, defaultdict(set)
    for tag, mine, code, typ, *fields in read(root/f'{db}-distribution.tsv.gz'):
        if tag == 'sensor':
            if code in sensors or not code.startswith(mine):
                raise ValueError('测点重复或不属于本矿')
            sensors[code] = (mine,fields[0],fields[1])
        elif typ == '001' and sensors[code][:2] == (mine,'FAN_LOCAL'):
            starts[code].add(seconds(fields[0]))
    links=[]
    for fan,(mine,kind,address) in sorted(sensors.items()):
        if kind != 'FAN_LOCAL':
            continue
        gases = [{'code':code,'address':name} for code,(m,k,name) in sorted(sensors.items())
                 if m==mine and k=='CH4' and candidate(address,name)]
        links.append(dict(mine=MINES[mine],fan=fan,address=address,count=len(starts[fan]),gases=gases))
    return links,starts


def profile(root, db, end):
    links, starts = read_links(root,db)
    points = {code:dict(mine=MINES[mine]) for mine,code,gas,*_ in read(root/f'{db}-points.tsv.gz') if gas=='CH4'}
    checks=defaultdict(set)
    for item in links:
        for gas in item['gases']:
            if gas['code'] in points:
                checks[gas['code']].update(starts[item['fan']])
    checks = {k:v for k,v in checks.items() if v}
    blocks=defaultdict(list)
    for code,typ,a,b in read(root/f'{db}-events.tsv.gz'):
        if code in checks and typ in ('004','005','006','007','008'):
            blocks[code].append((seconds(a)-PAD,seconds(b)+PAD))
    # 只保留候选前后五分钟。原始标校和故障遮挡可从前后一天延伸进窗口。
    times={k:sorted(v) for k,v in checks.items()}
    kept=defaultdict(dict)
    for t in range(end-31*DAY, end+DAY, DAY):
        tag = 'edge' if t in (end-31*DAY,end) else 'raw'
        rows = read(root/f'{db}-{tag}-{stamp(t)[:10]}.tsv.gz')
        data=raw_day((r for r in rows if r[0] in checks),points,defaultdict(Counter),blocks)
        for code,raw in data.items():
            ts=times[code]
            for tm,value in raw.items():
                n=bisect_left(ts,tm-299)
                if n<len(ts) and ts[n]<=tm+300:
                    kept[code][tm]=value
    results=[]
    for code,ts in times.items():
        mask=Mask(blocks[code])
        samples=sorted(kept[code]),kept[code]
        for at in ts:
            value=compare(samples,mask,at)
            results.append(dict(mine=points[code]['mine'],gas=code,start=stamp(at),values=value))
    changes=[item['values'][2] for item in results if item['values']]
    print(db, '局扇点',len(links),'有候选',sum(bool(l['gases']) for l in links),'有矿报',sum(l['count']>0 for l in links),
          '有矿报且有候选',sum(bool(l['gases'] and l['count']) for l in links), '测点时刻',len(results),
          '有效时段及分位',quantiles(changes),'达到0.02/0.05/0.1/0.2', [sum(x>=i for x in changes) for i in (.02,.05,.1,.2)])
    return dict(links=links,results=results)


if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('dir',type=Path)
    cli.add_argument('--db',choices=['sg','tg','xj'],required=True)
    args=cli.parse_args()
    if args.dir.resolve().is_relative_to(Path(__file__).resolve().parents[1]):
        cli.error('含现场测点的文件请存仓库外')
    end=seconds((args.dir/'window.txt').read_text().strip())
    result=profile(args.dir,args.db,end)
    (args.dir/f'{args.db}-fan-gas.json').write_text(json.dumps(result,ensure_ascii=False))
