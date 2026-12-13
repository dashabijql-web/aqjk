from datetime import datetime
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from a7_report import MINUTE, SECTIONS, report, schedule

FIRST = datetime(2026, 12, 12, 22, 30)
SLOTS = schedule(FIRST)


def attempt(at, a=0, b=0):
    clocks = ', '.join(f'{k}={at}:05' for k in ('xj', 'tg', 'sg'))
    sections = ''.join(f'\n== {s}' for s in SECTIONS)
    return f'接口 updateTime = {at}:05，各库 dataTime = {{{clocks}}}\n{sections}\nA 档 {a} 项不一致、B 档 {b} 项不一致\n'


class A7ReportTest(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.progress = self.root / '进度.txt'
        self.progress.touch()

    def save(self, at, body=None, code=0, end=None):
        path = self.root / datetime.strptime(at, MINUTE).strftime('%Y%m%d-%H%M.txt')
        path.write_text(f'北京时间 {at}:01 对账 本机\n{body or attempt(at)}退出码 {code}\n', encoding='utf8')
        if end:
            with self.progress.open('a', encoding='utf8') as f:
                print(f'{end} 退出码 {code}', file=f)
        return path

    def test_full_schedule_excludes_smoke_and_partial(self):
        self.save('2026-12-12 18:50')
        for s in SLOTS:
            self.save(s, end=s)
        self.assertEqual(SLOTS[-1], '2026-12-15 16:00')
        self.save('2026-12-15 16:20').write_bytes(b'\xe4')
        result = report(self.root, FIRST)
        self.assertTrue(result['exactSchedule'])
        self.assertEqual(result['zero'], 12)
        self.assertEqual([r['status'] for r in result['unregistered']], ['zero', 'incomplete'])

    def test_retry_distinguishes_first_and_final(self):
        body = attempt(SLOTS[0], 1, 2) + '第一遍退出码 1，2 分钟后再跑一遍\n' + attempt('2026-12-12 22:32')
        self.save(SLOTS[0], body, end='2026-12-12 22:33')
        row = report(self.root, FIRST)['rounds'][0]
        self.assertEqual(row['firstDifferences'], [[1, 2]])
        self.assertEqual(row['status'], 'zero')

    def test_warnings_missing_parts_and_failed_retry(self):
        self.save(SLOTS[0], '!! B 档可能夹不住\n' + attempt(SLOTS[0]), end=SLOTS[0])
        self.save(SLOTS[1], attempt(SLOTS[1]).replace('tg=', 'other='), end=SLOTS[1])
        self.save(SLOTS[2], attempt(SLOTS[2]).replace(SECTIONS[-1], ''), end=SLOTS[2])
        self.save(SLOTS[3], attempt(SLOTS[3], 0, 2), 1, SLOTS[3])
        self.save(SLOTS[4], attempt(SLOTS[4]) + '第一遍退出码 1，2 分钟后再跑一遍\n', end=SLOTS[4])
        result = report(self.root, FIRST)
        self.assertEqual(result['zero'], 0)
        self.assertEqual([r['status'] for r in result['rounds']], ['checkCoverage']*3 + ['differences', 'missingSummary'])

    def test_off_schedule_and_bad_progress(self):
        self.save('2026-12-12 18:50', end=SLOTS[0])
        late = '2026-12-13 00:22'
        self.save(late, end=late)
        result = report(self.root, FIRST)
        self.assertEqual(result['zero'], 1)
        self.assertFalse(result['exactSchedule'])
        self.assertIn(late, result['offSchedule'])
        self.assertIn(SLOTS[1], result['missingSlots'])
        self.save(SLOTS[1], end=SLOTS[1])
        with self.assertRaises(ValueError):
            report(self.root, FIRST)
