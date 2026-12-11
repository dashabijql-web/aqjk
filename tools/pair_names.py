import re, sys, collections
MINES = {'652201028630':('新疆','哈密能源'),'652923021494':('新疆','天山俄矿'),'652923021507':('新疆','夏阔坦'),'654226009814':('新疆','赛尔六矿'),'654226019550':('新疆','红山能源'),
         '610301006605':('陕甘','郭家河'),'620823009201':('陕甘','新安'),'620823009202':('陕甘','百贯沟'),'620823009203':('徐州','张双楼'),'110201801000':('托管','森泰'),'141026014453':('托管','玉华')}
rows=[l.rstrip('\n').split('\t') for l in open(sys.argv[1],encoding='utf-8') if l.strip()]
out=[]  # (mine, kind, code, name, problem, suggestion)
ok=collections.Counter(); tot=collections.Counter()

# ---------- 局扇：一个是主、一个是备 ----------
# 12-11 用户纠正：矿上写法不止"主 / 备"，"工作 / 备用""主 / 副"也是主备关系，都认；只有真看不出主备的才列
FAN_DROP=['掘进工作面','掘进面','掘面','工作面','局部通风机','主局扇','备局扇','局通','局部','局扇','主风机','备风机','副风机','风机','主扇','备扇','主机','备机','工作','备用','前机','后机','一级','二级','开停','主','备','副']
BEI = r'备|副(?:局部|局扇|风机|机|扇)'      # 备、备用、备机、副风机、副局部通风机
ZHU = r'主|工作(?!面)'                       # 主、主机、工作（"工作面"不算）
def fan_role(n):
    return '备' if re.search(BEI, n) else '主' if re.search(ZHU, n) else None
def fill_zhu(roles):
    # 12-11 用户纠正（夏阔坦主扇"一级1# / 备用一级1#"）：同一地点有带"备"的、没有明写"主"的，不带的就是主
    return [ro or '主' for ro in roles] if '备' in roles and '主' not in roles else roles
def fan_loc(n):
    s=re.sub(r'[12一二]号','',n)
    for t in FAN_DROP: s=s.replace(t,'')
    return re.sub(r'[\d\-#\s]+$','',s)
fans=[r for r in rows if r[1]=='1001' or r[1]=='1004']
g=collections.defaultdict(list)
for r in fans: g[(r[0],fan_loc(r[3]))].append(r)
for (m,loc),ms in g.items():
    roles=fill_zhu([fan_role(r[3]) for r in ms])
    tot[(m,'局扇')]+=len(ms)
    good = all(roles) and '主' in roles and '备' in roles
    if good: ok[(m,'局扇')]+=len(ms); continue
    norole=[r for r,ro in zip(ms,roles) if ro is None]
    for r,ro in zip(ms,roles):
        n=r[3]
        if ro is None:
            if '主' in roles and '备' in roles: p,s='同一地点已有主机、备机，这个没写是哪台，像是这个地点的汇总信号','是汇总信号的话请注明"汇总"；是单独一台的话写明主或备'
            else: p,s='名字里没有"主"或"备"，看不出是主机还是备机','名字里加上"主"或"备"（写"工作 / 备用""主 / 副"也行）；如果是整个地点的汇总信号，请注明'
        elif norole:
            ok[(m,'局扇')]+=1; continue  # 这台写得对，同组别的改好就配上了
        else:
            other='备' if ro=='主' else '主'
            sib=[x for x in ms if x is not r]
            near=[k[1] for k in g if k[0]==m and k[1]!=loc and k[1].replace('+','')==loc.replace('+','')]
            p='同一地点找不到对应的%s机'%other + ('（这个地点只有这一个局扇传感器）' if not sib else '') + ('；和"%s"那组只差一个"+"，可能是同一地点'%near[0] if near else '')
            s='核对%s机的名字：地点要和这台写得一样'%other
        out.append((m,'局扇',r[2],n,p,s))

# ---------- 主扇：同一风井 1号 / 2号，或者一主一备（12-11 用户纠正：天山俄矿"主扇一级 / 备扇一级"一看就是一对，主 / 备也认） ----------
MAIN_DROP=['主要通风机','主通风机','通风机','主通','风机','主扇','备扇','主一','主二','备一','备二','开停','一级','二级','一路','二路','前机','后机','电机','备用']
def main_unit(n):
    m=re.search(r'([12一二])\s*[号#](?!电机)',n)
    if m: return {'一':'1','二':'2'}.get(m.group(1),m.group(1))
    m=re.search(r'(?:主通|通风机|风机)([12])(?![\d#号])',n)
    return m.group(1) if m else None
def main_loc(n):
    s=re.sub(r'[12一二]\s*[号#]','',n)
    s=re.sub(r'(主通|通风机|风机)[12](?![\d#号])',r'\1',s)
    for t in MAIN_DROP: s=s.replace(t,'')
    return re.sub(r'[\d\-#\s]+$','',s)
mains=[r for r in rows if r[1]=='1010']
g=collections.defaultdict(list)
for r in mains: g[(r[0],main_loc(r[3]))].append(r)
names=collections.Counter((r[0],r[3]) for r in mains)
for (m,loc),ms in g.items():
    tot[(m,'主扇')]+=len(ms)
    units=[main_unit(r[3]) for r in ms]
    hasbei=any(('备' in r[3] or ('主' in r[3].replace('主要','').replace('主通','').replace('主扇','') )) for r in ms)
    roles=fill_zhu(['备' if re.search(BEI,r[3]) else '主' if re.search(ZHU,r[3].replace('主要','').replace('主通','')) else None for r in ms])
    good = (all(units) and set(units)=={'1','2'} and not hasbei) or (all(roles) and set(roles)=={'主','备'})
    if good and all(names[(r[0],r[3])]==1 for r in ms): ok[(m,'主扇')]+=len(ms); continue
    for r,u in zip(ms,units):
        n=r[3]
        jushan=[x[3] for x in fans if x[0]==m and x[3].startswith(n) and x[3]!=n]
        if names[(r[0],n)]>1 and good: p,s='这个名字下有两个测点、读数一样，看不出两个各是什么信号','两个分别写明是什么信号；如果是重复接的，留一个'
        elif not re.search(r'通风机|风机|主扇|主通',n) and jushan: p,s='类型登记成主扇，名字只有地点；同一地点已有局扇"%s"等%d个，这个像是那里局扇的汇总信号或重复'%(jushan[0],len(jushan)),'核对：是局扇的话类型改成局扇，名字写明是哪一台，或注明"汇总"'
        elif not re.search(r'通风机|风机|主扇|主通',n): p,s='名字只有地点，看不出是哪台主扇','核对类型；是主扇的话写明是哪一台（主 / 备、1号 / 2号都行）'
        elif hasbei: p,s='这组主扇有的写"1号/2号"、有的写"备用"，混着写，看不出哪两台是一对','统一一种写法：要么"1号 / 2号"，要么"主 / 备"（同一风井；一级、二级电机照旧写在后面）'
        elif u is None: p,s='名字里看不出是哪一台（没写主 / 备，也没写1号 / 2号）','名字里写明是哪一台（主 / 备、1号 / 2号都行）；如果是两台合在一起的汇总信号，请注明'
        else: p,s='同一风井找不到另一台（%s号的另一台）'%u,'核对另一台的名字：风井写法一致、一个"1号"一个"2号"'
        out.append((m,'主扇',r[2],n,p,s))

# ---------- 风门：同一地点 风门1 / 风门2 ----------
def door_no(n):
    m=re.search(r'风门\s*([12一二])\s*[号#]?\s*$',n) or re.search(r'([12一二])\s*[号#]?\s*风门\s*$',n)
    if not m: return None
    return {'一':'1','二':'2'}.get(m.group(1),m.group(1))
def door_loc(n):
    s=re.sub(r'风门\s*[12一二]\s*[号#]?\s*$','风门',n)
    s=re.sub(r'[12一二]\s*[号#]?\s*风门\s*$','风门',s)
    return s
doors=[r for r in rows if r[1]=='1002']
g=collections.defaultdict(list)
for r in doors: g[(r[0],door_loc(r[3]))].append(r)
# 只有一个传感器、名字也没编号的，再看同矿有没有只差"行人/行车/专回/外段/里段"的，可能是一组
def sim_key(n): return re.sub('行人|行车|专回|外段|里段','',n)
lone=[ms[0] for ms in g.values() if len(ms)==1 and door_no(ms[0][3]) is None]
sim=collections.defaultdict(list)
for r in lone: sim[(r[0],sim_key(r[3]))].append(r[3])
for (m,loc),ms in g.items():
    tot[(m,'风门')]+=len(ms)
    nos=[door_no(r[3]) for r in ms]
    good = len(ms)>=2 and all(nos) and set(nos)=={'1','2'} and len(ms)==2
    if good: ok[(m,'风门')]+=len(ms); continue
    for r,no in zip(ms,nos):
        n=r[3]
        if '防爆门' in n or '安全门' in n: p,s='是风井的防爆门 / 安全门，不是成对的风门','矿上确认一下即可，不用改名'
        elif '风门' not in n: p,s='名字里没有"风门"，看不出是什么门','核对：是风门的话按"××风门1 / ××风门2"改名'
        elif len(ms)==1 and no is None and len(sim[(m,sim_key(n))])>1:
            other='、'.join('"%s"'%x for x in sim[(m,sim_key(n))] if x!=n)
            if re.search('行人|行车',n): p,s='同一地点还有%s，看不出两个是前后两道（一组），还是同一道风门墙上并排的两扇'%other,'前后两道：改成"××风门1 / ××风门2"；并排的两扇：请注明另一道风门有没有装传感器'
            else: p,s='和%s名字相近，看不出是不是同一组的两道'%other,'是同一组的话，改成"××风门1 / ××风门2"、地点写得一样；不是的话请注明'
        elif len(ms)==1 and no is None: p,s='这个地点只有这一个风门传感器，看不出另一道是哪个','同一组两道风门改成"××风门1 / ××风门2"；这组如果只装了一个传感器，请注明'
        elif len(ms)==1: p,s='写了"%s"，但找不到同一地点的另一道（地点写法可能不一致）'%('风门'+no),'核对另一道风门的名字：地点要写得一样，一个"1"一个"2"'
        elif no is None: p,s='同一地点另一道写了编号，这道没写','加上"1"（另一道是"2"）' if '2' in nos else '加上"1"或"2"'
        elif None in nos: ok[(m,'风门')]+=1; continue  # 这道写对了，同组那道加上编号就配上了
        else: p,s='同一地点编号重复或超过两道','核对编号'
        out.append((m,'风门',r[2],n,p,s))

import json
json.dump({'mines':MINES,'out':out,'ok':{'|'.join(k):v for k,v in ok.items()},'tot':{'|'.join(k):v for k,v in tot.items()}},open(sys.argv[2],'w',encoding='utf-8'),ensure_ascii=False)
for kind in ['局扇','主扇','风门']:
    print('==',kind)
    for m in MINES:
        t=tot[(m,kind)]; o=ok[(m,kind)]
        if t: print('  %-5s 共%3d 认得出%3d 要改%3d'%(MINES[m][1],t,o,t-o))
for x in out:
    if x[1]!='风门': print(MINES[x[0]][1],x[1],x[3],'|',x[4])
