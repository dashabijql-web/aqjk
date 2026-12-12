import unittest
from datetime import date,timedelta
from gas_trial import package


class GasTrialTest(unittest.TestCase):
    def setUp(self):
        self.end = date(2026,12,13)
        p = dict(mine='玉华',code='14102601445301MN00441',address='测试点',gas='CH4',limit=1,asOf='2026-12-13 02:00:00')
        q = dict(p,mine='森泰',code='11020180100001MN00011')
        at='2026-12-12 08:00:00'
        common = dict(p,time=at,before=.2,value=.4,delta=.2,equal=True)
        self.report=dict(points=[p,q],daily={(self.end-timedelta(days=i)).isoformat():
            {name:dict(points=1, rawRows=10, rawPairs=9, statRows=3, statTriples=1) for name in ['玉华','森泰']}
            for i in range(1,31)},windows={'玉华':{'stepWindows':1},'森泰':{}},rows=[
                dict(common,kind='A',gap=60),dict(common,kind='B',margin=.2,start=at,after=.1,average=.3,original=at),
                dict(common,kind='C',margin=.05,after=.25,following=.05)])

    def test_one_mine_per_batch_and_actual_comparison_windows(self):
        empty, mine = package(self.report,'tg',self.end)
        self.assertEqual(empty['rows'],[])
        self.assertEqual(mine['rawDays'],30)
        cases={r['kind']:r for r in mine['rows']}
        self.assertEqual(cases['C']['start'],'2026-12-12 02:00:00')
        self.assertEqual(cases['C']['observed'],'2026-12-12 10:00:00')
        self.assertEqual(cases['B']['start'],'2026-12-12 07:55:00')
        self.assertEqual(cases['A']['start'],'2026-12-12 07:59:00')

    def test_rejects_cross_mine_mixed_dates_and_wrong_threshold(self):
        for patch in [dict(mine='森泰'),dict(time='2026-12-13 00:00:00'),dict(equal=False),dict(gap=91)]:
            with self.assertRaises(ValueError):
                package(dict(self.report,rows=[dict(self.report['rows'][0],**patch)]),'tg',self.end)
        self.report['daily'].popitem()
        with self.assertRaises(ValueError):
            package(self.report,'tg',self.end)
