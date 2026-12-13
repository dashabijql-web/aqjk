"""对照留存的单矿原表，只读核对气体变化和局扇回执。仅输出计数和行号。"""
import argparse
from collections import Counter
from dataclasses import dataclass
from datetime import datetime
import json
import math
from pathlib import Path

from gas_replay import MINES


@dataclass(frozen=True)
class Layout:
    header: int
    key: tuple
    reply: int
    labels: tuple
    choices: tuple


# 列号从 A=0 算起。中间三列可填写，其余原始数据随整行排序。
GAS = Layout(11, (1, 2, 3), 12, ('核实情况', '实际原因', '处理情况'),
             ('确认变化', '数据异常', '无法核实', '待补资料'))
FAN = Layout(6, (3, 6), 7, ('对应关系', '对应的甲烷编码', '核实说明'),
             ('确认对应', '不对应', '另有测点', '无法核实'))
SAMPLE = Layout(7, (2, 3), 7, GAS.labels, GAS.choices)


def read_book(path):
    try:
        from openpyxl import load_workbook
    except ImportError as exc:
        raise SystemExit('读取回执需要带 openpyxl 的 Python 环境') from exc
    wb = load_workbook(path, read_only=True, data_only=False, keep_links=False)
    try:
        result = {}
        for sheet in wb:
            rows = []
            for row in sheet.rows:
                if any(c.data_type in ('e', 'f') for c in row) and sheet.title != '核实总览':
                    raise ValueError('明细含公式或错误，请检查第 %d 行' % (len(rows) + 1))
                values = [c.value for c in row]
                while values and values[-1] is None:
                    values.pop()
                rows.append(tuple(values))
            result[sheet.title] = rows
        return result
    finally:
        wb.close()


def same(a, b):
    # Excel 另存可能保留到 15 位有效数字。时间、文本、整数和空值严格比较。
    if type(a) in (float, int) and type(b) in (float, int):
        if type(a) is type(b) is int:
            return a == b
        return math.isclose(a, b, rel_tol=1e-14)
    return type(a) is type(b) and a == b


def index_rows(rows, layout, code):
    if len(rows) < layout.header or rows[layout.header - 1][layout.reply:layout.reply+3] != layout.labels:
        raise ValueError('反馈栏位置或标题不匹配')
    width = len(rows[layout.header-1])
    result = {}
    for n, row in enumerate(rows[layout.header:], layout.header + 1):
        if not row:
            continue
        if len(row) > width:
            raise ValueError(f'第 {n} 行超出原表列范围')
        row = row + (None,) * (width - len(row))
        key = tuple(row[i] for i in layout.key)
        unmatched = layout == FAN and row[5] == '未匹配' and row[6] is None
        if key in result or (not unmatched and any(v is None for v in key)):
            raise ValueError(f'第 {n} 行缺少标识或重复')
        if layout != FAN and not isinstance(row[2], datetime):
            raise ValueError(f'第 {n} 行时刻格式异常')
        if layout != GAS and row[1] != MINES[code]:
            raise ValueError(f'第 {n} 行矿井不符')
        for col in ((3, 6) if layout == FAN and not unmatched else (3,)):
            if not isinstance(row[col], str) or not row[col].startswith(code):
                raise ValueError(f'第 {n} 行测点不属于该矿')
        k = layout.reply
        result[key] = n, row[:k] + row[k+3:], row[k:k+3]
    return result


def check_sheet(before, after, layout, code):
    if before[:layout.header] != after[:layout.header]:
        raise ValueError('清单说明或表头改变，请核对批次')
    ref = index_rows(before, layout, code)
    received = index_rows(after, layout, code)
    if ref.keys() != received.keys():
        raise ValueError(f'缺少 {len(ref.keys()-received.keys())} 行，多出 {len(received.keys()-ref.keys())} 行')
    counts = Counter()
    incomplete = []
    for key, (n, cells, fields) in received.items():
        _, original, blank = ref[key]
        if any(v is not None for v in blank):
            raise ValueError('请用留存的空白清单作原表')
        if not all(same(a, b) for a, b in zip(original, cells, strict=True)):
            raise ValueError(f'第 {n} 行原始字段有变动')
        if any(x is not None and not isinstance(x, str) for x in fields):
            raise ValueError(f'第 {n} 行请按文本填写反馈')
        state, reason, action = ((v or '').strip() for v in fields)
        if state and state not in layout.choices:
            raise ValueError(f'第 {n} 行核实选项不符')
        if layout == FAN and reason and not reason.startswith(code):
            raise ValueError(f'第 {n} 行另填测点需核对所属矿')
        needs_code = state == '另有测点' or (state == '确认对应' and key[-1] is None)
        if (not state and (reason or action)) or (needs_code and not reason):
            incomplete.append(n)
        counts[state or '未选'] += 1
    return {'行数': len(ref), '选项': dict(counts), '需补查行号': incomplete}


def check(before, after):
    mines = set(before).intersection(MINES.values())
    if len(mines) != 1:
        raise ValueError('请使用单矿原表')
    mine = mines.pop()
    code = next(k for k, name in MINES.items() if name == mine)
    layouts = {mine: GAS, '局扇位置核对': FAN, '局扇矿报样例': SAMPLE}
    if set(after) != set(before) or not {mine, '核实总览', '逐日覆盖'} <= set(before) <= {*layouts, '核实总览', '逐日覆盖'}:
        raise ValueError('工作表清单不一致或混入其他矿')
    if len(before['核实总览']) < 5 or not before['逐日覆盖']:
        raise ValueError('原表缺少日期或每日覆盖')
    if before['核实总览'][4:5] != after['核实总览'][4:5] or before['逐日覆盖'] != after['逐日覆盖']:
        raise ValueError('日期或每日覆盖不符，请核对批次')
    result = {}
    for name, layout in layouts.items():
        if name in before:
            try:
                result[name] = check_sheet(before[name], after[name], layout, code)
            except ValueError as exc:
                raise ValueError(f'{name}表 {exc}') from exc
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('original', type=Path)
    parser.add_argument('returned', type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(check(read_book(args.original), read_book(args.returned)), ensure_ascii=False, indent=2))
    except ValueError as exc:
        parser.error(str(exc))
