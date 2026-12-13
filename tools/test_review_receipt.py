from datetime import datetime
import unittest

from review_receipt import check, GAS, FAN, MINES

CODE, MINE = next(iter(MINES.items()))
TIME = datetime(2026, 10, 1)


def sheet(layout, rows):
    return [()] * (layout.header - 1) + [(None,) * layout.reply + layout.labels] + rows


def candidate(kind, *reply):
    return (None, kind, TIME, CODE + '-1', '位置', '甲烷', 0, .2, None, .2, 1, '达线', *reply)


def template():
    return {'核实总览': [()] * 4 + [('同一批次',)], '逐日覆盖': [(MINE, TIME)],
            MINE: sheet(GAS, [candidate('突升'), candidate('尖峰')]),
            '局扇位置核对': sheet(FAN, [(None, MINE, '位置', CODE+'-2', 1, '未匹配')])}


class ReceiptTest(unittest.TestCase):
    def test_blank_and_reordered(self):
        after = template()
        after[MINE][-2:] = [candidate('尖峰', '待补资料'), candidate('突升', '确认变化', '原因', '处置')]
        result = check(template(), after)
        self.assertEqual(result[MINE]['选项'], {'待补资料': 1, '确认变化': 1})
        self.assertEqual(result['局扇位置核对']['选项'], {'未选': 1})
        self.assertNotIn('原因', str(result))

    def test_empty_candidates_still_checks_fans(self):
        before, after = template(), template()
        for book in (before, after):
            del book[MINE][GAS.header:]
        after['局扇位置核对'][-1] += (None, '另有测点')
        result = check(before, after)
        self.assertEqual(result[MINE]['行数'], 0)
        self.assertEqual(result['局扇位置核对']['需补查行号'], [7])
        after['局扇位置核对'][-1] += (CODE+'-3',)
        self.assertEqual(check(before, after)['局扇位置核对']['需补查行号'], [])

    def test_wrong_mine_or_period(self):
        for name, value in [('核实总览', [('上个月',)]), ('逐日覆盖', []), ('其他矿', [])]:
            with self.subTest(name=name), self.assertRaises(ValueError):
                check(template(), {**template(), name: value})
        after = template()
        after['局扇位置核对'][-1] += (None, '另有测点', '其他矿编码')
        with self.assertRaises(ValueError):
            check(template(), after)

    def test_missing_duplicate_changed(self):
        for entry in [[], [candidate('突升')], [candidate('尖峰')[:6] + (.1,) + candidate('尖峰')[7:]],
                      [candidate('尖峰', '错误选择')], [candidate('尖峰', True)]]:
            after = template()
            after[MINE][-1:] = entry
            with self.subTest(entry=entry), self.assertRaises(ValueError):
                check(template(), after)

    def test_comment_alone_is_not_confirmation(self):
        after = template()
        after[MINE][-1] += (None, '原因')
        result = check(template(), after)[MINE]
        self.assertEqual(result['需补查行号'], [13])
        self.assertEqual(result['选项'], {'未选': 2})
        with self.assertRaises(ValueError):
            check(after, after)
