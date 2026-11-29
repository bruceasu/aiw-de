"""Starting point for the two FD-153 pilot work items."""

import unittest


def shipping_fee(subtotal):
    return 500


def apply_discount(subtotal, discount):
    return subtotal - discount


class PilotAcceptance(unittest.TestCase):
    def test_shipping_requirement(self):
        self.assertEqual(shipping_fee(4_999), 500)
        self.assertEqual(shipping_fee(5_000), 0)
        self.assertEqual(shipping_fee(5_001), 0)

    def test_discount_bug(self):
        self.assertEqual(apply_discount(500, 800), 0)
        self.assertEqual(apply_discount(500, 100), 400)


if __name__ == "__main__":
    unittest.main()
