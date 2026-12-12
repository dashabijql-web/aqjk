import gzip
from collections import Counter, defaultdict
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from gas_replay import DAY, Mask, hours, jumps, peaks, percentile, raw_day, replay, seconds, stamp, stat_day, steps

CH4 = dict(mine='新安', limit=1, gas='CH4', code='x')
CO = dict(mine='玉华', limit=24, gas='CO', code='y')
CLEAR = Mask([])


class GasTest(unittest.TestCase):
    def test_jump_across_day_and_boundary(self):
        h = Counter()
        rows = list(jumps(CH4, {-30: .1, 30: .3, 120: .51, 121: 1, 123: 0, 150: .5}, CLEAR, 0, 150, h, Counter()))
        self.assertEqual([(x['delta'], x['equal']) for x in rows], [(.2, True), (.21, False)])
        self.assertEqual(percentile(h), 1)
        self.assertEqual(next(jumps(CO, {0: 1, 1: 6}, CLEAR, 0, 2, h, Counter()))['gap'], 1)

    def test_jump_breaks(self):
        for values in [{0: 0, 91: .7}, {0: 0, 30: None, 60: .7}, {0: 0, 60: 1}]:
            self.assertFalse(list(jumps(CH4, values, CLEAR, 0, DAY, Counter(), Counter())))
        for p, mask in [(dict(CH4, limit=None), CLEAR), (CH4, Mask([(10, 10)]))]:
            self.assertFalse(list(jumps(p, {0: 0, 30: .3}, mask, 0, DAY, Counter(), Counter())))

    def test_conflicts_are_order_independent_and_mask_is_inclusive(self):
        rows = [('x', stamp(t), st, val) for t, st, val in
                [(0, '0', '1'), (0, '0', '2'), (0, '0', '1'), (30, '0', 'nan'), (35, '', '3'), (40, '4', '4'), (50, '128', '5')]]
        for seq in [rows, reversed(rows)]:
            blocks = defaultdict(list)
            samples = raw_day(seq, {'x': CH4}, defaultdict(Counter), blocks)
            self.assertTrue(all(v is None for v in samples['x'].values()))
            mask = Mask(blocks['x'])
            self.assertTrue(mask.hits(-860, -860) and mask.hits(950, 950))
            self.assertFalse(mask.hits(951, 952))

    def test_spike_both_sides_and_duplicate(self):
        rows = [('y', stamp(t + 300), stamp(t + 599), '0', '1', str(v), stamp(t + 20), stamp(t + 20))
                for t, v in [(-300, 2), (0, 6), (0, 6), (300, 1)]]
        q = defaultdict(Counter)
        def detect(r, mask=CLEAR):
            data = stat_day(r, {'y': CO}, q)
            return list(peaks(CO, data['y'], mask, 0, 300, Counter()))
        self.assertEqual(detect(rows)[0]['time'], stamp(20))
        self.assertEqual(q['玉华']['statRepeat'], 1)
        self.assertFalse(detect(rows, Mask([(302, 302)])))
        self.assertFalse(detect(rows[:-1]))
        self.assertFalse(detect(rows + [(*rows[1][:5], '7', *rows[1][6:])]))
        self.assertFalse(detect([(*rows[0][:5], '6', *rows[0][6:]), *rows[1:]]))

    def test_hour_equal_weight_rejects_gaps(self):
        values = {t: 0 for t in range(0, 3600, 60)}
        values.update({t: 1 for t in range(60)})
        self.assertAlmostEqual(dict(hours(values, CLEAR))[0], 1 / 60)
        self.assertFalse(dict(hours(values, Mask([(1, 1)]))))
        self.assertFalse(dict(hours({k: v for k, v in values.items() if not 300 <= k < 600}, CLEAR)))

    def test_both_step_directions_and_recovery(self):
        def detect(values):
            return list(steps(CH4, values, Counter(), 0, DAY))
        for base, value in [(.1, .2), (.25, .1)]:
            h = {i: base if i < 0 else value for i in range(-6, 4)}
            self.assertEqual([x['delta'] for x in detect(h)], [round(value - base, 6)])
            self.assertFalse(detect({**h, 1: base, 2: base, 3: base}))
            del h[-1]
            self.assertFalse(detect(h))

    def test_step_boundary_uses_weaker_hour_before_display_rounding(self):
        for sign in (1, -1):
            h = dict.fromkeys(range(-6, 0), 0.10000049)
            h.update({0: .10000049 + sign * .08, 1: .10000049 + sign * .0500004})
            row, = steps(CH4, h, Counter(), 0, DAY)
            self.assertEqual((row['equal'], row['margin'], row['following']), (True, .05, sign * .05))
            h[1] += sign * .000001
            self.assertFalse(next(steps(CH4, h, Counter(), 0, DAY))['equal'])
            h[1] -= sign * .000002
            self.assertFalse(list(steps(CH4, h, Counter(), 0, DAY)))

    def test_files_and_midnight(self):
        start = seconds('2026-12-01')
        code = '62082300920101MN0001001'
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            def write(name, rows):
                with gzip.open(root / ('sg-' + name + '.tsv.gz'), 'wt', encoding='utf8') as f:
                    for row in rows:
                        f.write('\t'.join(map(str, row)) + '\n')
            write('points', [(code[:12], code, 'CH4', '测试', 1, '%CH4', stamp(start + 2 * DAY))])
            write('events', [])
            for offset in (-DAY, 0, DAY):
                day = stamp(start + offset)[:10]
                write('stats-' + day, [])
                write(('raw-' if not offset else 'edge-') + day,
                      [(code, stamp(start + t), 0, .1 if t < 0 else .4) for t in range(max(-21600, offset), min(offset + DAY, DAY + 3600), 60)])
            report = replay(root, 'sg', start, start + DAY)
            self.assertEqual([r['kind'] for r in report['rows']], ['A', 'C'])
            self.assertTrue(all(r['unreliable'] and r['time'] == stamp(start) for r in report['rows']))
            self.assertEqual(report['windows']['新安']['stepWindows'], 24)
            self.assertEqual(report['daily']['2026-12-01']['新安']['statPoints'], 0)
            write('events', [(code, '007', stamp(start - 120), stamp(start - 60))])
            self.assertFalse(replay(root, 'sg', start, start + DAY)['rows'])
