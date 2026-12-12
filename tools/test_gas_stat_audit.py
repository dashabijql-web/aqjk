import unittest

from gas_replay import stamp
from gas_stat_audit import audit_day, compare, readings


class AuditTest(unittest.TestCase):
    def test_conflicting_raw_and_bad_status(self):
        rows = [('a', stamp(t), st, v) for t, st, v in
                [(0, '0', '2'), (0, '0', '1'), (0, '0', '2'), (5, '4', '6'),
                 (8, '0', 'nan'), (9, '0', '1'), (9, '0', '1')]]
        for data in (rows, reversed(rows)):
            self.assertEqual(readings(data, {'a': '玉华'}), {'a': [(9, 1)]})
        with self.assertRaises(ValueError):
            readings(rows, {})

    def test_raw_comparison(self):
        raw = [(0, 1), (299, 3), (300, 4)]
        self.assertEqual(compare(raw, 0, 1, 3), '相同')
        self.assertEqual(compare(raw, 0, 0, 3), '包含')
        self.assertEqual(compare(raw, 0, 1, 2), '超出')
        self.assertEqual(compare(raw, 301, 1, 3), '无数')

    def test_midnight_and_duplicates(self):
        row = ('a', stamp(0), stamp(299), '1', '1', '1', stamp(-300), stamp(-300))
        points = {'a': '玉华', 'b': '玉华'}
        raw = {'a': [(-300, 1), (0, 2)]}
        q = audit_day([row, row], 0, points, raw)['玉华']
        self.assertEqual((q['行'], q['空格'], q['无统计点日'], q['多出行']), (2, 575, 1, 1))
        self.assertEqual((q['原峰越段'], q['调整仍越段'], q['前移相同'], q['超出']), (2, 0, 1, 1))
        conflict = (*row[:5], '2', *row[6:])
        for rows in ([row, conflict, row], [conflict, row, row]):
            q = audit_day(rows, 0, points, raw)['玉华']
            self.assertEqual((q['多出行'], q['冲突起点'], q['超出']), (2, 1, 0))

    def test_bad_fields_and_shift(self):
        rows = [('a', stamp(0), stamp(300), '1', '1', '1', stamp(-1000000), stamp(0)),
                ('a', stamp(300), '', '0', '2', '1', '', '')]
        q = audit_day(rows, 0, {'a': '天山俄矿'}, {})['天山俄矿']
        self.assertEqual((q['加百万秒'], q['不可用峰时'], q['调整仍越段']), (1, 1, 0))
        self.assertEqual((q['段长异常'], q['数值异常'], q['缺峰时'], q['无法核值'], q['无数']), (1, 1, 1, 1, 1))
        with self.assertRaises(ValueError):
            audit_day(rows, 86400, {'a': '天山俄矿'}, {})
