import unittest
from benchmark_ocr import distance, rates

class MetricsTest(unittest.TestCase):
    def test_error_rates_and_script_separation(self):
        scores = rates('नेपाल test', 'नेपाल best')
        self.assertEqual(scores['nepali_cer'], 0)
        self.assertEqual(scores['english_cer'], .25)
        self.assertEqual(scores['wer'], .5)
        self.assertEqual(distance('abc', 'abcd'), 1)
        self.assertEqual(distance('abcd', 'abc'), 1)

    def test_absent_script_is_unmeasured(self):
        self.assertIsNone(rates('test', 'test')['nepali_cer'])
        self.assertIsNone(rates('', 'text')['cer'])

if __name__ == '__main__':
    unittest.main()
