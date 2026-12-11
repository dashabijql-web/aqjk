"""把 pair_names.py 的结果做成给领导、矿上看的 Excel。
用法：python -I tools/pair_names_xlsx.py 结果.json 输出.xlsx "数据时间" ["更正说明"]（要 openpyxl）
12-11 改：风门不再核对（矿上说一个风门一个测点，内部两个传感器不单独上传）；主备的认法照用户纠正放宽（见 pair_names.py）。"""
import json, sys
from openpyxl import Workbook
from openpyxl.styles import Alignment, Border, Font, PatternFill, Side
from openpyxl.utils import get_column_letter

d = json.load(open(sys.argv[1], encoding='utf-8'))
dst, when = sys.argv[2], sys.argv[3]
note = sys.argv[4] if len(sys.argv) > 4 else None
MINES = d['mines']
order = list(MINES)
KINDS = ['局扇', '主扇']  # 风门 12-11 起不核对
REGIONS = ['新疆', '陕甘', '徐州', '托管']
rows = sorted([x for x in d['out'] if x[1] in KINDS], key=lambda x: (REGIONS.index(MINES[x[0]][0]), order.index(x[0]), KINDS.index(x[1]), x[3], x[2]))
tot = {tuple(k.split('|')): v for k, v in d['tot'].items()}
bad = {}
for x in rows: bad[(x[0], x[1])] = bad.get((x[0], x[1]), 0) + 1

FONT = '微软雅黑'
thin = Side(style='thin', color='B7BEC8')
BOX = Border(left=thin, right=thin, top=thin, bottom=thin)
HEAD = PatternFill('solid', fgColor='1F3A5F')
BAND = PatternFill('solid', fgColor='F2F5F9')
FILL = PatternFill('solid', fgColor='FFF7E0')
WRAP = Alignment(wrap_text=True, vertical='top')
MID = Alignment(horizontal='center', vertical='center', wrap_text=True)

def f(size=11, bold=False, color='1A1A1A'): return Font(name=FONT, size=size, bold=bold, color=color)
def head(ws, r, vals):
    for i, v in enumerate(vals, 1):
        c = ws.cell(r, i, v); c.font = f(11, True, 'FFFFFF'); c.fill = HEAD; c.alignment = MID; c.border = BOX

wb = Workbook()

# ---------- 说明 ----------
ws = wb.active; ws.title = '说明'
ws.sheet_view.showGridLines = False
for col, w in zip('ABCDEFG', [10, 12, 15, 15, 15, 15, 15]): ws.column_dimensions[col].width = w
r = 1
ws.cell(r, 1, '安全监控成对传感器名称核对清单' + ('（更正版）' if note else '')).font = f(16, True); r += 1
ws.cell(r, 1, '数据：%s 联网平台三个库（新疆、陕甘、托管）里正在用的测点' % when).font = f(10, color='666666'); r += 2
if note:
    ws.merge_cells(start_row=r, start_column=1, end_row=r, end_column=7)
    c = ws.cell(r, 1, note); c.font = f(11, True, 'C00000'); c.alignment = Alignment(wrap_text=True, vertical='center')
    ws.row_dimensions[r].height = 20 * max(2, -(-int(sum(0.55 if ord(ch) < 128 else 1 for ch in note)) // 44)); r += 2
ws.merge_cells(start_row=r, start_column=1, end_row=r, end_column=7)
c = ws.cell(r, 1, '要核对的%d个测点，每个的测点编码、现在的名字、问题和建议，都列在第二页「要核对的测点」（点这一行跳过去）' % len(rows))
c.font = Font(name=FONT, size=11, bold=True, color='C00000', underline='single'); c.alignment = Alignment(wrap_text=True, vertical='center')
c.hyperlink = "#'要核对的测点'!A1"; c.fill = PatternFill('solid', fgColor='FFF7E0')
ws.row_dimensions[r].height = 40; r += 2

def wid(t): return sum(0.55 if ord(ch) < 128 else 1 for ch in t)
def para(title, lines):
    global r
    ws.cell(r, 1, title).font = f(12, True, '1F3A5F'); r += 1
    for t in lines:
        ws.merge_cells(start_row=r, start_column=1, end_row=r, end_column=7)
        c = ws.cell(r, 1, t); c.font = f(); c.alignment = WRAP
        ws.row_dimensions[r].height = 20 * max(1, -(-int(wid(t)) // 46)); r += 1
    r += 1

para('一、为什么要核对', [
    '新平台准备这样判断报警：',
    '·局扇（局部通风机）：每个地点一主一备，主机停了备机自动接上，所以只停一台不算报警，主、备两台同时停才报警（现在天天报的"局扇停"，多半是每天的主备切换试验）。',
    '·主扇（主要通风机）：同一风井两台，两台同时停才报警。',
    '系统靠测点名字认出哪两台是一对。名字看不出主备的就配不上对，看不出是不是两台都停了。所以请各矿核对下表列出的测点。',
    '·风门不用核对、不用改名（一个风门就是一个测点）。',
])

ws.cell(r, 1, '二、命名规则').font = f(12, True, '1F3A5F'); r += 1
head(ws, r, ['类别', '规则', None, None, '现在写对的例子', None, None])
ws.merge_cells(start_row=r, start_column=2, end_row=r, end_column=4); ws.merge_cells(start_row=r, start_column=5, end_row=r, end_column=7); r += 1
for k, rule, ex in [
    ('局扇', '名字里能看出哪台主、哪台备就行："主/备""工作/备用""主/副"都可以；一台带"备用"、另一台不带，不带的算主。同一地点的两台，地点写得一样；一级、二级电机照旧写在后面', '夏阔坦：…局通工作一级 / …局通备用一级；张双楼：24905材料道主局部通风机 / 24905材料道副局部通风机'),
    ('主扇', '和局扇一样，能看出主备就行；同一风井的两台写"1号/2号"（1#/2#）也可以', '天山俄矿：主通风机主扇一级 / 主通风机备扇一级；张双楼：东回风井1号主通风机 / 东回风井2号主通风机'),
]:
    ws.cell(r, 1, k).alignment = MID
    ws.merge_cells(start_row=r, start_column=2, end_row=r, end_column=4); ws.merge_cells(start_row=r, start_column=5, end_row=r, end_column=7)
    ws.cell(r, 2, rule); ws.cell(r, 5, ex)
    for i in range(1, 8):
        c = ws.cell(r, i); c.border = BOX; c.font = f(10.5, i == 1)
        if i > 1: c.alignment = Alignment(wrap_text=True, vertical='center')
    ws.row_dimensions[r].height = 64; r += 1
r += 1

ws.cell(r, 1, '三、各矿要核对的个数').font = f(12, True, '1F3A5F'); r += 1
head(ws, r, ['片区', '矿井'] + KINDS + ['合计要核对']); r += 1
sums = [0] * (len(KINDS) + 1)
NC = len(KINDS) + 3
for i, m in enumerate(sorted(order, key=lambda m: (REGIONS.index(MINES[m][0]), order.index(m)))):
    vals = [MINES[m][0], MINES[m][1]]
    n = 0
    for j, k in enumerate(KINDS):
        b, t = bad.get((m, k), 0), tot.get((m, k), 0)
        vals.append('%d / %d' % (b, t) if t else '—'); n += b; sums[j] += b
    vals.append(n); sums[-1] += n
    for j, v in enumerate(vals, 1):
        c = ws.cell(r, j, v); c.font = f(10.5, j == NC); c.alignment = MID; c.border = BOX
        if i % 2: c.fill = BAND
    r += 1
for j, v in enumerate(['合计', None] + sums, 1):
    c = ws.cell(r, j, v); c.font = f(10.5, True); c.alignment = MID; c.border = BOX
ws.merge_cells(start_row=r, start_column=1, end_row=r, end_column=2); r += 1
ws.cell(r, 1, '"3 / 20"的意思是：这个矿共20个，其中3个要核对；每个测点见第二页。').font = f(9.5, color='666666'); r += 2

para('四、请注意', [
    '1、名字在矿上的监控系统里改，改完照常上传就行。',
    '2、"要核对的测点"表最后一列"矿上核对结果"请矿上填，比如：已改名、是汇总信号、是重复的测点、不是主扇。',
    '3、上一版清单里列了、已经照着改了名的，只要名字能看出主备，就不用再改回来。',
])
ws.page_setup.orientation = 'portrait'; ws.page_setup.fitToWidth = 1; ws.page_setup.fitToHeight = 0
ws.sheet_properties.pageSetUpPr.fitToPage = True

# ---------- 要核对的测点 ----------
ws = wb.create_sheet('要核对的测点')
cols = [('序号', 6), ('片区', 7), ('矿井', 10), ('类别', 7), ('测点编码', 30), ('现在的名字', 34), ('问题', 44), ('建议怎么改', 44), ('矿上核对结果', 22)]
head(ws, 1, [c[0] for c in cols])
for i, (_, w) in enumerate(cols, 1): ws.column_dimensions[get_column_letter(i)].width = w
ws.row_dimensions[1].height = 24
prev = None; band = False
for i, x in enumerate(rows, 1):
    m, k, code, name, p, s = x
    if (m, k) != prev: band = not band; prev = (m, k)
    vals = [i, MINES[m][0], MINES[m][1], k, code, name, p, s, None]
    for j, v in enumerate(vals, 1):
        c = ws.cell(i + 1, j, v); c.font = f(10); c.border = BOX
        c.alignment = MID if j in (1, 2, 3, 4) else WRAP
        if j == 9: c.fill = FILL
        elif band: c.fill = BAND
    lines = max(wid(p) / 19, wid(s) / 19, wid(name) / 14, 1)  # 宁可宽一点也别截字
    ws.row_dimensions[i + 1].height = 16 * int(lines + 0.99) + 4
ws.freeze_panes = 'A2'
ws.auto_filter.ref = 'A1:I%d' % (len(rows) + 1)
ws.print_title_rows = '1:1'
ws.page_setup.orientation = 'landscape'; ws.page_setup.paperSize = ws.PAPERSIZE_A4
ws.page_setup.fitToWidth = 1; ws.page_setup.fitToHeight = 0
ws.sheet_properties.pageSetUpPr.fitToPage = True
wb.save(dst)
print('写好', dst, '共', len(rows), '行')
