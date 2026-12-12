from collections import Counter
import unittest
from gas_replay import Mask
from stable_profile import update


class StableProfileTests(unittest.TestCase):
    def test_split_discontinuities_and_masks(self):
        longest = Counter()
        update({0: 0, 90: 0, 100: None, 120: 0, 135: 0, 150: 2, 180: 2, 210: 2, 320: 2},
               Mask([(190, 200)]), None, longest)
        self.assertEqual(dict(longest), {'zero': 90, 'positive': 30})

    def test_carry_forward(self):
        longest = Counter()
        prior = update({86310: 1, 86370: 1}, Mask([]), None, longest)
        update({86460: 1, 86465: 0}, Mask([]), prior, longest)
        self.assertEqual(longest['positive'], 150)
