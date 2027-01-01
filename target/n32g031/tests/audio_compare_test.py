"""Negative controls for audio comparisons. No original image or emulator needed."""
import sys
import unittest

from compare import audio_differences, describe, unique_results


def observation(edges, frames=(), request=0):
    return frames, [], (), '', edges, request


class AudioComparison(unittest.TestCase):
    def test_periodic_loss_and_reordering(self):
        def sample(*frames):
            return list(enumerate(frames)), [], (0, 0, 0, 0), '', [], None
        a, b = '01001700', '01000031'
        for changed in (sample(a), sample(b, a), sample(a, b, b)):
            self.assertTrue(any('periodic frames differ' in issue
                                for issue in describe('idle', sample(a, b), changed)))

    def test_start_relative_to_request(self):
        def rise(delay, request):
            return observation([(request + delay, 'B13', 1)], request=request)

        stock = rise(6012, -2500)
        self.assertFalse(audio_differences('amp after start', stock, rise(6500, -1800)))
        for bad in (rise(60000, -2500), rise(5500, -2500), observation([]),
                    observation([(4000, 'B13', 1)], request=None)):
            self.assertTrue(audio_differences('amp after start', stock, bad))

    def test_extra_pulses_and_order(self):
        edges = [(6500, 'B13', 1), (8000, 'B6', 0), (8090, 'B13', 0)]
        stock = observation(edges)
        for width in (1, 10, 700):
            changed = edges[:1] + [(7000, 'B13', 0), (7000 + width, 'B13', 1)] + edges[1:]
            self.assertTrue(audio_differences('amp after start', stock, observation(changed)))
        swapped = [edges[0], (8000, 'B13', 0), (8090, 'B6', 0)]
        self.assertTrue(audio_differences('amp after start', stock, observation(swapped)))

    def test_replies_and_duplicate_names(self):
        frames = [(1, '01000002'), (200, '01000003')]
        for bad in (frames[::-1], frames + [(300, '01000003')]):
            self.assertTrue(audio_differences('mute', observation([], frames), observation([], bad)))
        jobs = [((phase, 'mute and beep', 'original'), phase) for phase in ('ready', 'settled')]
        self.assertEqual(len(unique_results(jobs)), 2)
        with self.assertRaises(ValueError):
            unique_results(jobs + jobs)


if __name__ == '__main__':
    import audio_conformance_test
    suite = unittest.TestSuite()
    suite.addTests(unittest.defaultTestLoader.loadTestsFromModule(sys.modules[__name__]))
    suite.addTests(unittest.defaultTestLoader.loadTestsFromModule(audio_conformance_test))
    result = unittest.TextTestRunner().run(suite)
    sys.exit(not result.wasSuccessful())
