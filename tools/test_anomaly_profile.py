import unittest
from anomaly_profile import rolling, quantiles


class ProfileTests(unittest.TestCase):
    def test_boundary_duplicates_and_unordered(self):
        self.assertEqual(rolling([3600, 0, 0], 3600), 1)
        self.assertEqual(rolling([3599, 3600, 0, 3601], 3600), 3)
        self.assertEqual(rolling([], 3600), 0)

    def test_nearest_rank(self):
        self.assertEqual(quantiles(range(1, 101)), (100, 50, 90, 95, 99, 100))
        self.assertEqual(quantiles([]), (0, None, None, None, None, None))
