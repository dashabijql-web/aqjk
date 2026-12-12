import json
import unittest
from datetime import datetime, timedelta, timezone
from soak_report import DAY, FULL, browser, backend


class ReportTest(unittest.TestCase):
    def trace(self, minutes, end=True):
        t = datetime(2026, 12, 12, tzinfo=timezone.utc)
        yield json.dumps(dict(event='start', mode='dev-mock-home', channel='chrome', version='x', revision='r',
                              duration=DAY, at=t.isoformat()))
        for i in minutes:
            yield json.dumps(dict(event='sample', at=(t+timedelta(minutes=i)).isoformat(), elapsed=i*60000,
                                  usedSize=2000000, nodes=i, documents=1, jsEventListeners=4, errors=0, unchanged=0, maxInterval=60000))
        if end:
            yield json.dumps(dict(event='end', errors=0, unchanged=0, maxInterval=60000))

    def test_needs_full_day_end_and_continuity(self):
        self.assertFalse(browser(self.trace(range(40)))['covered24h'])
        self.assertFalse(browser(self.trace(range(1441), False))['covered24h'])
        self.assertFalse(browser(self.trace([0,1440]))['covered24h'])
        full = browser(self.trace(range(1441)))
        self.assertTrue(full['covered24h'])
        self.assertEqual(full['screens']['首页']['nodes']['hourlyLow']['1'], 60)

    def test_full_tour_rejects_skipped_steps(self):
        rows = list(map(json.loads, self.trace(range(len(FULL) * 2))))
        rows[0]['mode'] = 'dev-mock-full'
        for row, screen in zip(rows[1:], FULL * 2):
            row['screen'] = screen
        result = browser(map(json.dumps, rows))
        self.assertEqual(result['screens']['简报']['n'], 2)
        self.assertFalse(result['covered24h'])
        del rows[11]
        with self.assertRaises(ValueError):
            browser(map(json.dumps, rows))

    def batch(self, ms, n=1, avg=1000, start=1):
        yield f'log A9 JVM startMs={start} uptimeMs={ms} heapBytes=1 committedBytes=2 maxBytes=4 nonHeapBytes=1'
        for name in ('xj','sg','tg'):
            yield f'log A9 SQL db={name} query=5 分钟统计 count={n} errors=1 avgUs={avg} maxUs=9000'

    def test_weighted_sql_and_restart(self):
        a = list(self.batch(60000))
        b = list(self.batch(360000, 9, 2000))
        out = backend(a+b)
        self.assertEqual(out['errors'], 6)
        self.assertEqual(out['queries'][0]['avgMs'], 1.9)
        self.assertFalse(out['covered24h'])
        self.assertEqual(backend(a[:-1]+b)['incompleteBatches'], 1)
        with self.assertRaises(ValueError):
            backend(a+list(self.batch(360000,start=2)))
        with self.assertRaises(ValueError):
            backend(a+a)

    def test_sql_coverage_needs_every_database(self):
        data = [line for t in range(60000, DAY+60001, 300000) for line in self.batch(t)]
        self.assertTrue(backend(data)['covered24h'])
        self.assertFalse(backend(data[:-1])['covered24h'])
        self.assertFalse(backend(data[8:])['covered24h'])
