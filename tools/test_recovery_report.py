from datetime import datetime
import json
import unittest
from recovery_report import summarize


class RecoveryReportTest(unittest.TestCase):
    mine = '100000000001'
    def report(self, lines):
        return summarize(lines,self.mine,datetime(2026,12,12,10,46),datetime(2026,12,12,11,36),datetime(2026,12,12,11,36))

    def grab(self, t, kind='CDSS', name='测点实时数据', stamp='20261212104600'):
        return f'2026-12-12 {t},000 INFO FetchThread:1 - ------{self.mine}------获取[{name}]文件1：{self.mine}_{kind}_{stamp}.txt[20]字节'

    def test_groups_and_retry_boundary(self):
        items = [self.grab('11:41:00'), self.grab('11:36:00'),self.grab('11:40:59','TJSJ','测点统计数据'),
                 self.grab('11:36:00','YCBJ','测点异常报警'),self.grab('11:42:00',stamp='20261212113600')]
        out = self.report(items)
        self.assertEqual(out['firstGrabsByTime'],[['CDSS','YCBJ'],['TJSJ']])
        self.assertEqual(out['grabSpanSeconds'],300)
        self.assertEqual(out['files']['CDSS']['uniqueFiles'],1)
        self.assertEqual(out['files']['CDSS']['grabs'],2)
        self.assertEqual(out['files']['CDSS']['grabsAtOrAfterFiveMinutes'],1)
        self.assertEqual(out['files']['TJSJ']['grabsAtOrAfterFiveMinutes'],0)

    def test_no_data_not_completion(self):
        out=self.report([self.grab('11:36:00').replace(self.mine,'100000000002'), self.grab('11:36:00',stamp='20261212104559')])
        self.assertIsNone(out['grabSpanSeconds'])
        self.assertEqual(len(out['missingTypes']),3)

    def test_wrong_type_and_private_text(self):
        filename=f'{self.mine}_CDSS_20261212104600.txt'
        out=self.report([self.grab('11:40:00',name='测点统计数据'),self.grab('99:00:00'),
                        f'2026-12-12 11:36:01,005 ERROR service - 处理Sql错误：{filename} private',
                        f'2026-12-12 11:36:03,100 DEBUG service - 处理结束，删除文件：{filename}'])
        self.assertEqual(out['malformed'],2)
        self.assertEqual(out['files']['CDSS']['fileErrors'],1)
        self.assertEqual(out['files']['CDSS']['debugFinishes'],1)
        self.assertNotIn('private',json.dumps(out))
        self.assertNotIn(self.mine,json.dumps(out))

    def test_errors_can_follow_filename_without_separator(self):
        file = f'{self.mine}_CDSS_20261212104600.txt'
        lines = [f'2026-12-12 11:38:00,820 ERROR service - 处理Sql错误：{file}{msg}'
                 for msg in ('ORA-00000', '12.30', 'SQL error')]
        lines.append(lines[1].replace('处理Sql错误', '根据测点实时数据更新测点基础信息数据出错-测点值'))
        out = self.report(lines + [self.grab('11:40:00').replace('.txt[', '.txtbackup[')])
        self.assertEqual(out['files']['CDSS']['fileErrors'], 4)
        self.assertEqual(out['files']['CDSS']['grabs'], 0)
        self.assertEqual(out['malformed'], 1)

    def test_first_grabs_after_deadline_separate_from_retries(self):
        items = [self.grab('11:41:15'), self.grab('11:35:55'), self.grab('11:41:00', stamp='20261212104601'),
                 self.grab('11:41:16', stamp='20261212104601')]
        files = self.report(items)['files']
        self.assertEqual(files['CDSS']['grabsAtOrAfterFiveMinutes'], 3)
        self.assertEqual(files['CDSS']['firstSeenAtOrAfterFiveMinutes'], 1)
        self.assertEqual(files['CDSS']['lastFirstGrab'], '2026-12-12T11:41:00')
        self.assertEqual(files['CDSS']['lastFirstGrabOffsetSeconds'], 300)
        self.assertIsNone(files['YCBJ']['lastFirstGrabOffsetSeconds'])
        self.assertEqual(self.report([items[1]])['files']['CDSS']['lastFirstGrabOffsetSeconds'], -5)
