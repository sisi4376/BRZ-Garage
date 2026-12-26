"""GUI lifecycle and signal display contracts; no Bluetooth hardware required."""
import asyncio
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'tools/obd-studio'))
from PySide6.QtWidgets import QApplication
from PySide6.QtTest import QTest
from obd_recorder_gui import Job, Window, decode

APP = QApplication.instance() or QApplication([])


class StudioTests(unittest.TestCase):
    def test_probe_progress_precedes_polling_state(self):
        window = Window()
        try:
            window.on_event(dict(kind='pid_probe_start', first='0100', last='01FF', total=256))
            self.assertIn('正在探测', window.badge.text())
            self.assertIn('0/256', window.state_detail.text())
            window.on_event(dict(kind='pid_probe_progress', tested=160, total=256, valid_count=3))
            self.assertIn('160/256', window.state_detail.text())
            self.assertIn('有效 3 项', window.state_detail.text())
            window.on_event(dict(kind='pid_probe_end', tested=256, valid=['010C', '019D']))
            window.on_event(dict(kind='enhanced_probe_start', total=127))
            self.assertIn('多模块', window.state_detail.text())
            window.on_event(dict(kind='enhanced_probe_progress', tested=30, total=127, valid_count=2))
            self.assertIn('30/127', window.state_detail.text())
            window.on_event(dict(kind='enhanced_probe_end', tested=127, valid=[{}, {}]))
            window.on_event(dict(kind='poll_plan', commands=['010C', '019D']))
            self.assertIn('正在录制', window.badge.text())
            self.assertIn('2 类请求', window.state_detail.text())
        finally:
            window.close()

    def test_same_did_from_different_modules_has_separate_rows(self):
        window = Window()
        try:
            for header, value in [('7E0', '01'), ('7A2', 'FF'), ('7A3', '20')]:
                window.on_event(dict(kind='reply', command='22122F', header=header, phase='poll',
                    hex=f'62 12 2F {value}\r>'.encode().hex(), t=1, complete=True))
            self.assertEqual(window.table.rowCount(), 3)
            for header, value in [('7E0', '01'), ('7A2', 'FF'), ('7A3', '20')]:
                key = '22122F' if header == '7E0' else header + '/22122F'
                row = window.rows[key]
                self.assertEqual(window.table.item(row, 0).text(), header + '/22122F')
                self.assertIn('62 12 2F ' + value, window.table.item(row, 3).text())
            window.on_event(dict(kind='reply', command='010C', header='7E0', phase='poll',
                hex=b'41 0C 1F 40\r>'.hex(), t=2, complete=True))
            window.on_event(dict(kind='replay_reply', command='010C', header='7A2',
                hex=b'41 0C 00 00\r>'.hex(), t=3, complete=True))
            self.assertEqual(window.cards['010C'].text(), '2000')
        finally:
            window.close()

    def test_zc6_oil_card_rejects_incomplete_reply(self):
        window = Window()
        try:
            payload = bytearray([0] * 40)
            payload[:2] = b'\x61\x01'
            payload[-5] = 125
            event = dict(kind='reply', phase='poll', command='2101',
                         hex=(payload.hex(' ') + '\r>').encode().hex(), t=1, complete=True)
            window.on_event(event)
            self.assertEqual(window.cards['015C'].text(), '85')
            window.on_event(dict(event, complete=False, t=2))
            self.assertEqual(window.cards['015C'].text(), '—')
        finally:
            window.close()

    def test_full_mode_preserves_slow_samples_on_display_and_replay(self):
        window = Window()
        try:
            window.on_event(dict(kind='replay_info', duration=100, pids=47, profile='all'))
            window.on_event(dict(kind='replay_reply', command='010D', hex=b'41 0D 3C\r>'.hex(),
                complete=True, client='gauge', timeline=dict(t=20, sampled_at=0, cycle=0)))
            self.assertEqual(window.cards['010D'].text(), '60')
            window.last_values['010D'] -= 100
            window.tick()
            self.assertEqual(window.cards['010D'].text(), '60')
            self.assertEqual(window.profile.itemData(0), 'zd8-mt')
            self.assertEqual([window.profile.itemData(i) for i in range(4)], ['zd8-mt', 'zd8-at', 'zc6-mt', 'zc6-at'])
        finally:
            window.close()

    def test_small_windows_keep_stop_visible_and_contents_reachable(self):
        window = Window()
        window.show()
        try:
            for width, height in [(1220, 688), (1024, 600), (800, 500), (640, 420)]:
                window.resize(width, height)
                QTest.qWait(30)
                window.reflow_cards()
                APP.processEvents()
                self.assertEqual(window.width(), width)
                self.assertEqual(window.height(), height)
                stop = window.stop_button
                self.assertTrue(window.rect().contains(stop.mapTo(window, stop.rect().bottomRight())))
                self.assertEqual(window.data_scroll.horizontalScrollBar().maximum(), 0)
                window.side_scroll.ensureWidgetVisible(window.record_button)
                APP.processEvents()
                viewport = window.side_scroll.viewport()
                self.assertTrue(viewport.rect().contains(window.record_button.mapTo(viewport, window.record_button.rect().center())))
            self.assertEqual(window._columns, 2)
            window.log_toggle.setChecked(True)
            APP.processEvents()
            self.assertLessEqual(window.height(), 420)
        finally:
            window.close()

    def test_replay_metrics_use_source_time_and_reset_on_loop(self):
        window = Window()
        try:
            for t in range(61):
                for command, response in [('010D', b'41 0D 3C\r>'), ('010C', b'41 0C 1F 40\r>'), ('0110', b'41 10 07 21\r>'), ('015E', b'41 5E 00 00\r>')]:
                    window.on_event(dict(kind='replay_reply', command=command, hex=response.hex(),
                        complete=True, client='gauge', timeline=dict(t=t, sampled_at=t, cycle=0)))
            self.assertEqual(window.metric_values['distance_km'].text(), '1.00')
            self.assertEqual(window.metric_values['fuel_l'].text(), '0.100')
            self.assertEqual(window.metric_values['average_l100km'].text(), '10.0')
            window.on_event(dict(kind='replay_reply', command='010D', hex=b'41 0D 3C\r>'.hex(),
                complete=True, client='gauge', timeline=dict(t=0, sampled_at=0, cycle=1)))
            self.assertEqual(window.metric_values['distance_km'].text(), '0.00')
            self.assertEqual(window.metric_values['fuel_l'].text(), '—')
        finally:
            window.close()

    def test_decoding_rejects_partial_and_no_data(self):
        self.assertEqual(decode('010C', '41 0C 1F 40')[1], 2000)
        self.assertEqual(decode('0105', '41 05 28')[1], 0)
        self.assertIsNone(decode('010C', 'NO DATA'))
        self.assertIsNone(decode('010C', '41 0C 1F'))
        self.assertIsNone(decode('010C', '41 0D 32'))

    def test_grouped_display_and_trip(self):
        window = Window()
        try:
            raw = b'010\r0: 41 0C 0C 80 0D 20\r1: 10 01 F4 44 80 00 0E\r2: 7F 0F 44\r>'
            event = dict(kind='reply', command='010C0D10440E0F', complete=True, phase='poll', hex=raw.hex())
            window.on_event(dict(event, t=0))
            window.on_event(dict(event, t=1))
            self.assertEqual(window.count, 2)
            self.assertEqual(window.table.rowCount(), 6)
            self.assertEqual(window.table.item(window.rows['010E'], 2).text(), '-0.5 °')
            self.assertEqual(window.cards['010C'].text(), '800')
            self.assertAlmostEqual(window.trip.distance_km, 32 / 3600)
            self.assertAlmostEqual(window.trip.fuel_l, 5 / 14.7 / 745)
        finally:
            window.close()

    def test_display_clears_failed_value_and_stale_value(self):
        window = Window()
        try:
            event = dict(kind='reply', command='010C', complete=True, phase='poll',
                         hex=b'41 0C 1F 40\r>'.hex(), byte_count=14)
            window.on_event(event)
            self.assertEqual(window.cards['010C'].text(), '2000')
            self.assertEqual(window.count, 1)
            window.last_values['010C'] -= 16
            window.tick()
            self.assertEqual(window.cards['010C'].text(), '—')
            window.on_event(dict(event, hex=b'NO DATA\r>'.hex()))
            self.assertEqual(window.cards['010C'].text(), '—')
            self.assertEqual(window.table.rowCount(), 1)
        finally:
            window.close()

    def test_stop_waits_for_async_cleanup(self):
        seen = []
        class SlowJob(Job):
            async def execute(self):
                seen.append('started')
                try:
                    await asyncio.sleep(60)
                finally:
                    await asyncio.sleep(.02)
                    seen.append('saved')
        job = SlowJob('record', None)
        job.start()
        for _ in range(100):
            QTest.qWait(10)
            if seen:
                break
        job.stop()
        self.assertTrue(job.wait(3000))
        self.assertEqual(seen, ['started', 'saved'])

    def test_stop_before_thread_starts(self):
        class NeverJob(Job):
            async def execute(self):
                raise AssertionError('Cancelled job must not start')
        job = NeverJob('scan', None)
        errors = []
        job.failed.connect(errors.append)
        job.stop()
        job.start()
        self.assertTrue(job.wait(3000))
        APP.processEvents()
        self.assertFalse(errors)


if __name__ == '__main__':
    unittest.main()
