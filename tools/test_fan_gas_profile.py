import unittest
from fan_gas_profile import candidate, compare
from gas_replay import Mask


class FanGasTests(unittest.TestCase):
    def test_same_place(self):
        self.assertTrue(candidate('110505运输巷掘进面局部工作一级','110505运输巷掘面-T1甲烷'))
        self.assertTrue(candidate('2406进风巷掘进面主局扇1','2406进风巷掘进面回风激光甲烷T2'))
        self.assertFalse(candidate('110505运输巷掘进面局部工作一级','110505材料巷掘面-T1甲烷'))
        self.assertFalse(candidate('110505局扇','110505运输巷掘面-T1甲烷'))
        self.assertFalse(candidate('110505材料巷局扇','110505材料巷掘进机T1甲烷'))
        self.assertFalse(candidate('110505材料巷局扇','110505材料巷掘进面T12甲烷'))

    def test_cross_midnight_relative_minutes_and_missing(self):
        v={i:(.1 if i<0 else .15) for i in range(-300,301,60)}
        v[300]=None
        self.assertEqual(compare((sorted(v),v), Mask([]),0),[.1,.15,.05])
        self.assertIsNone(compare((sorted(v),v), Mask([(10,20)]),0))
        v[-120]=None
        self.assertIsNone(compare((sorted(v),v), Mask([]),0))
        del v[-120]
        self.assertIsNone(compare((sorted(v),v), Mask([]),0))
