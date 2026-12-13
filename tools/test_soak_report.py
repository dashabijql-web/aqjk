import gzip
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from datetime import datetime, timedelta, timezone
from soak_report import DAY, FULL, browser, backend, log_lines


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

    def test_capacity_and_external_storage_are_independent_and_optional(self):
        rows = list(map(json.loads, self.trace([0, 1, 60, 61])))
        for i, row in enumerate(rows[1:-1]):
            row.update(totalSize=32*2**20, embedderHeapUsedSize=5*2**20,
                       backingStorageSize=[16, 14, 17, 15][i]*2**20)
        screen = browser(map(json.dumps, rows))['screens']['首页']
        self.assertEqual(screen['heapCapacityMiB']['low'], 32)
        self.assertEqual(screen['embedderHeapMiB']['high'], 5)
        self.assertEqual(screen['backingStorageMiB']['hourlyLow'], {'0':14, '1':15})
        del rows[2]['backingStorageSize']
        self.assertIsNone(browser(map(json.dumps, rows))['screens']['首页']['backingStorageMiB'])
        self.assertEqual(browser(map(json.dumps, rows))['screens']['首页']['heapMiB']['last'], 1.91)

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

    def test_failed_connections_do_not_hide_behind_zero_sql_errors(self):
        def sampled(i):
            return [f'2026-12-12T12:{i*5:02}:00.000-08:00 '+r.replace('errors=1','errors=0')
                    for r in self.batch(60000+i*300000)]
        warning = '2026-12-12T12:04:00.000-08:00 WARN DbCollector : 新疆库 5 分钟统计失败：connection=private'
        slow = '2026-12-12T12:04:00.000-08:00 WARN OracleDb : 新疆库 慢查询「5 分钟统计」5100 毫秒'
        rows = sampled(0)+[warning,slow,warning,slow.replace('5100','2200')]+sampled(1)
        result = backend(rows)
        self.assertTrue(result['hasErrors'])
        self.assertEqual((result['sqlErrors'],result['collectorErrors'],result['slowTransactions']), (0,2,2))
        self.assertEqual(result['slowQueries'][0]['maxMs'],5100)
        self.assertNotIn('private',json.dumps(result))
        self.assertIsNone(result['collectorFailures'][0]['laterSuccessBatch'])
        rows += sampled(2)
        self.assertEqual(backend(rows)['collectorFailures'][0]['laterSuccessBatch'],'2026-12-12T12:10:00.000-08:00')
        self.assertIsNone(backend(rows+[warning])['collectorFailures'][0]['laterSuccessBatch'])

    def test_sql_failures_wait_for_same_query_and_database(self):
        def sample(i, bad=False, query='实时测点'):
            for line in self.batch(60000+i*300000, n=28, avg=500):
                if 'db=xj ' in line:
                    line = line.replace('5 分钟统计', query)
                if not bad or 'db=xj ' not in line:
                    line = line.replace('errors=1', 'errors=0')
                yield f'2026-12-12T12:{i*5:02}:00.000-08:00 '+line
        rows = list(sample(0, True)) + list(sample(1, True)) + list(sample(2, query='报警增量'))
        report = backend(rows)
        self.assertEqual(report['sqlErrors'], 2)
        self.assertTrue(all(x['nextCleanBatch'] is None for x in report['sqlFailureBatches']))
        rows += list(sample(3)) + list(sample(4)) + list(sample(5, True))
        failures = backend(rows)['sqlFailureBatches']
        self.assertEqual(len(failures), 3)
        self.assertEqual([x['batch']['uptimeMs'] for x in failures], [60000, 360000, 1560000])
        for failure in failures[:2]:
            self.assertEqual((failure['db'], failure['query']), ('xj', '实时测点'))
            self.assertEqual(failure['nextCleanBatch'], dict(at='2026-12-12T12:15:00.000-08:00',
                             uptimeMs=960000, count=28, errors=0, avgMs=0.5, maxMs=9))
        self.assertIsNone(failures[2]['nextCleanBatch'])

    def test_failure_stage_and_query_must_match(self):
        rows = ['2026-12-12T12:01:00.000-08:00 WARN DbCollector : 托管库 '+msg+'：private'
                for msg in ('实时一轮失败','报警增量失败（实时照常）','报警全量（首次）失败','补 24 小时统计失败')]
        for i in range(3):
            rows.extend('2026-12-12T12:10:00.000-08:00 '+r.replace('errors=1','errors=0')
                        for r in self.batch(60000+i*300000))
        result=backend(rows)
        self.assertEqual(result['collectorErrors'],4)
        self.assertTrue(all(r['laterSuccessBatch'] is None for r in result['collectorFailures']))
        self.assertNotIn('private',json.dumps(result))
        with self.assertRaises(ValueError):
            backend(rows+['WARN OracleDb : 托管库 慢查询「实时」'])

    def test_replay_requires_matching_stats_end_and_database(self):
        prefix = '2026-12-12T12:55:01.001-08:00 INFO DbCollector : 陕甘库 '
        daily = prefix+'停机补算完：2026-12-13 04:48:11～2026-12-13 04:50:15，读数 41411 条、回放 47 步、补判出 0 条（含后来对上矿上记录的），用时 2 秒'
        stats = prefix+'停机那段的 5 分钟统计补判完（到 2026-12-13 04:50:15）'
        rows = list(self.batch(60000))+[daily,stats.replace('陕甘库','新疆库'),stats.replace('04:50:15','04:50:16')]
        self.assertIsNone(backend(rows)['completedReplays'][0]['statsAt'])
        replay = backend(rows+[stats])['completedReplays'][0]
        self.assertEqual(replay['rows'],41411)
        self.assertEqual(replay['statsAt'],prefix.split()[0])

    def test_rolling_archives_continue_same_batch_and_detect_misordered_files(self):
        batches = list(self.batch(60000)) + list(self.batch(360000)) + list(self.batch(660000))
        with TemporaryDirectory() as tmp:
            a, b, current = [Path(tmp)/name for name in ('day.0.gz', 'day.1.gz', 'app.log')]
            a.write_bytes(gzip.compress(('\n'.join(batches[:6])+'\n').encode()))
            b.write_bytes(gzip.compress(('\n'.join(batches[6:8])+'\n').encode()))
            current.write_text('\n'.join(batches[8:]),encoding='utf8')
            self.assertEqual(backend(log_lines([a,b,current])), backend(batches))
            for files in ([b,a,current], [a,b,current,current]):
                with self.assertRaises(ValueError):
                    backend(log_lines(files))
            self.assertEqual(backend(log_lines([a,current]))['incompleteBatches'],1)
            b.write_bytes(b'broken')
            with self.assertRaises(gzip.BadGzipFile):
                backend(log_lines([a,b,current]))

    def test_recovery_and_processing_are_separate_from_successful_sql(self):
        rows = [r.replace('errors=1','errors=0') for r in self.batch(60000)]
        prefix = '2026-12-12T19:16:34.101-08:00 WARN DbCollector : 新疆库 '
        rows += [prefix+'hidden 单矿补算失败，保留任务稍后重试 secret'] * 2
        rows += [prefix+'单矿补算登记失败，下轮重试 hidden', prefix+'统计判报警查本机库出错 hidden',
                 prefix+'停机那段的 5 分钟统计连着 3 次出错，hidden',
                 prefix.replace('WARN','INFO')+'hidden 单矿补传回放完成 2026-12-13T10:01 至 2026-12-13T11:01:56，日表 1200 行']
        report = backend(rows)
        self.assertEqual((report['sqlErrors'],report['collectorErrors'],report['errorLogLines']), (0,0,0))
        self.assertTrue(report['hasErrors'])
        self.assertEqual({r['stage']:r['count'] for r in report['processingIssues']},
                         {'单矿重试':2,'单矿登记':1,'统计判定':1,'停机统计放弃':1})
        self.assertEqual(report['completedMineReplays'],[dict(db='xj',fromBeijing='2026-12-13T10:01',
            toBeijing='2026-12-13T11:01:56',rows=1200,completedAt=prefix.split()[0])])
        for token in ('hidden', 'secret'):
            self.assertNotIn(token,json.dumps(report))
        with self.assertRaises(ValueError):
            backend(rows+[prefix+'hidden 单矿补传回放完成'])

    def test_error_lines_without_sql_failure_and_non_failure_warnings(self):
        rows = [r.replace('errors=1','errors=0') for r in self.batch(60000)]
        rows.append('log WARN DbCollector : 托管库 hidden 的时钟和库差 77 秒')
        self.assertFalse(backend(rows)['hasErrors'])
        rows += ['log ERROR DerivedAlarmStore : 平台判出的这条写不进本机库，跳过 secret',
                 'log ERROR BriefJob : 简报生成中断 secret']
        report = backend(rows)
        self.assertEqual(report['errorLogLines'],2)
        self.assertTrue(report['hasErrors'])
        self.assertIsNone(report['processingIssues'][0]['db'])
        self.assertNotIn('secret',json.dumps(report))
