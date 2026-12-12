from unittest import TestCase
from ycbj_report import DATABASES, HEADER, distribution, report


def fixture():
    rows = ['\t'.join(HEADER)]
    for i in range(2):
        for db in DATABASES:
            prefix = f'{db}\t2026-12-13 09:00:{i*15:02}\t{i*15000}\t'
            if i and db == 'sg':
                rows.extend(prefix + phase for phase in ('start\t-1', 'end\t90', 'end\t121'))
            rows.append(prefix + f'poll\t{i}')
    return rows


class YcbjReportTest(TestCase):
    def test_clock_and_samples(self):
        result = report(fixture())
        self.assertEqual(result['sg']['start']['negative'], 1)
        self.assertEqual(result['sg']['end']['over90'], 1)
        self.assertEqual(result['sg']['end']['over120'], 1)
        self.assertIsNone(result['tg']['end']['p95'])
        self.assertEqual(result['xj']['invalidRowVisits'], 1)
        self.assertEqual(result['tg']['maxGapMs'], 15000)
        self.assertEqual(result['tg']['dbSpanSeconds'], 15)

    def test_nearest_rank_including_negatives(self):
        self.assertEqual(distribution(range(-1, 19))['p95'], 17)
        self.assertEqual(distribution([120])['over120'], 0)

    def test_incomplete_mixed_or_repeated(self):
        rows = fixture()
        for bad in (rows[:-1], rows[:-3], rows + rows[1:], rows[:1],
                    [r.replace('15000\tstart', '15001\tstart') for r in rows],
                    [r.replace('0\tpoll\t0', '0\tstart\t0') for r in rows]):
            with self.assertRaises(ValueError):
                report(bad)
