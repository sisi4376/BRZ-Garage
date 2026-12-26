"""Full discovery must ask unadvertised PIDs and preserve audit replies."""
import asyncio
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'tools/obd-studio'))
import obd_recorder as recorder


class Clock:
    now = 0.0

    def monotonic(self):
        return self.now


class Adapter:
    """Only advertises RPM, but actually answers several later-page PIDs."""
    clock = None
    fail_command = None
    failure = None
    no_positive = False
    replies = {
        '0100': b'41 00 00 10 00 00\r>',  # Only 0C; no next-page bit.
        '010C': b'41 0C 1F 40\r>',
        '010D': b'41 0C 1F 40\r>',  # Wrong PID, not a successful speed reply.
        '015E': b'7F 01 12\r>',
        '016D': b'00D\r0: 41 6D 1B 01 90 00\r1: 21 00 01 90 00 19 00\r>',
        '019D': b'41 9D 03 00 14 00 14\r>',
        '01A6': b'41 A6 00 00 30 39\r>',
        '221017': b'62 10 17 01\r>',
    }

    def __init__(self, *args, **kwargs):
        self.is_connected = True
        self.header = '7E0'
        chars = [SimpleNamespace(uuid=recorder.uuid16(0xFFF1), properties=['write', 'notify'])]
        self.services = SimpleNamespace(get_service=lambda uuid:
            SimpleNamespace(characteristics=chars) if uuid == recorder.uuid16(0xFFF0) else None)

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        pass

    async def start_notify(self, characteristic, callback):
        self.callback = callback

    async def write_gatt_char(self, characteristic, packet, response):
        command = packet.decode().strip()
        self.clock.now += .01
        if command == self.fail_command:
            self.callback(None, b'41 06')
            if isinstance(self.failure, asyncio.CancelledError):
                asyncio.get_running_loop().call_soon(asyncio.current_task().cancel)
            # Timeout case deliberately never delivers the ELM prompt.
            return
        if command.startswith('ATSH'):
            self.header = command[4:]
        result = b'OK\r>' if command.startswith('AT') else (self.replies.get(command, b'NO DATA\r>') if self.header == '7E0' else b'NO DATA\r>')
        if self.no_positive and not command.startswith('AT'):
            result = b'NO DATA\r>'
        for offset in range(0, len(result), 5):
            self.callback(None, result[offset:offset + 5])


class ProbeTests(unittest.IsolatedAsyncioTestCase):
    async def run_capture(self, folder, *, failure=None, no_positive=False, profile='all', extras=None):
        clock = Clock()
        adapter = type('ConfiguredAdapter', (Adapter,), {
            'clock': clock, 'fail_command': '0106' if failure else None,
            'failure': failure, 'no_positive': no_positive})
        path = Path(folder) / 'capture.jsonl'
        args = SimpleNamespace(address='FAKE', output=path, profile=profile,
            extra=(['019D', '221017', '221017'] if profile == 'all' else []) if extras is None else extras,
            duration=.12, interval=0, verbose=False)
        original_sleep = asyncio.sleep
        connection = recorder.ElmConnection

        async def sleep(seconds):
            clock.now += seconds
            await original_sleep(0)

        with patch.dict(sys.modules, bleak=SimpleNamespace(BleakClient=adapter)), \
                patch.object(recorder, 'time', clock), \
                patch.object(recorder, 'ElmConnection', lambda *a: connection(*a, timeout=.02)), \
                patch.object(asyncio, 'sleep', sleep), contextlib.redirect_stdout(io.StringIO()):
            await recorder.capture(args)
        return [json.loads(line) for line in path.read_text(encoding='utf-8').splitlines()]

    async def test_unadvertised_pids_are_probed_polled_and_replayable(self):
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.run_capture(folder)
            probe = [r for r in rows if r['kind'] == 'reply' and r['phase'] in ('probe', 'discovery')]
            self.assertEqual([r['command'] for r in probe], [f'01{p:02X}' for p in range(256)])
            self.assertTrue(all(r['complete'] for r in probe))
            self.assertEqual(bytes.fromhex(probe[5]['hex']), b'NO DATA\r>')
            self.assertEqual(bytes.fromhex(probe[0x5E]['hex']), b'7F 01 12\r>')
            result = next(r for r in rows if r['kind'] == 'pid_probe_end')
            self.assertEqual(result['tested'], 256)
            self.assertEqual(result['valid'], ['010C', '016D', '019D', '01A6'])
            plan = next(r for r in rows if r['kind'] == 'poll_plan')
            self.assertEqual(plan['commands'], result['valid'] + ['221017'])
            polls = [r for r in rows if r['kind'] == 'reply' and r['phase'] == 'poll']
            self.assertEqual(set(r['command'] for r in polls), set(plan['commands']))
            # Discovery takes >2.5 s in this clock, but all .12 s of requested
            # sampling still occurs after discovery, not before it.
            self.assertGreater(plan['t'], 2.5)
            self.assertGreaterEqual(rows[-1]['t'] - plan['t'], .12)
            self.assertLess(rows[-1]['t'] - plan['t'], .15)
            data = recorder.ReplayData(Path(folder) / 'capture.jsonl')
            self.assertIn(('7E0', '019D'), data.samples)
            self.assertEqual(data.discovery['7E0', '0100'].strip(), '41 00 00 10 00 00')

    async def test_interruption_preserves_partial_reply_without_successful_plan(self):
        for failure in (asyncio.CancelledError(), TimeoutError('reply deadline')):
            with self.subTest(failure=type(failure).__name__), tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(type(failure)):
                    await self.run_capture(folder, failure=failure)
                rows = [json.loads(line) for line in (Path(folder) / 'capture.jsonl').read_text().splitlines()]
                replies = [r for r in rows if r['kind'] == 'reply' and r['phase'] in ('probe', 'discovery')]
                self.assertEqual([r['command'] for r in replies], [f'01{p:02X}' for p in range(7)])
                self.assertFalse(replies[-1]['complete'])
                self.assertEqual(bytes.fromhex(replies[-1]['hex']), b'41 06')
                self.assertFalse(any(r['kind'] in ('pid_probe_end', 'poll_plan') for r in rows))
                self.assertEqual(rows[-2]['kind'], 'stop')
                self.assertEqual(rows[-1]['kind'], 'end')

    async def test_empty_probe_does_not_fall_back_to_unverified_core_pids(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(RuntimeError, 'No PIDs available'):
                await self.run_capture(folder, no_positive=True, extras=[])
            rows = [json.loads(line) for line in (Path(folder) / 'capture.jsonl').read_text().splitlines()]
            self.assertEqual(next(r for r in rows if r['kind'] == 'pid_probe_end')['valid'], [])
            self.assertFalse(any(r['kind'] == 'poll_plan' for r in rows))

    async def test_explicit_extra_still_runs_when_no_standard_pid_replies(self):
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.run_capture(folder, no_positive=True, extras=['221017', '221017'])
            self.assertEqual(next(r for r in rows if r['kind'] == 'pid_probe_end')['valid'], [])
            self.assertEqual(next(r for r in rows if r['kind'] == 'poll_plan')['commands'], ['221017'])
            polls = [r for r in rows if r['kind'] == 'reply' and r['phase'] == 'poll']
            self.assertTrue(polls)
            self.assertEqual(set(r['command'] for r in polls), {'221017'})

    async def test_core_profile_keeps_bitmap_discovery(self):
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.run_capture(folder, profile='gauge')
            self.assertFalse(any(r['kind'] == 'pid_probe_start' for r in rows))
            self.assertEqual(next(r for r in rows if r['kind'] == 'poll_plan')['commands'], ['010C'])

    def test_positive_reply_validation(self):
        self.assertTrue(recorder.has_mode01_data(0x6D, '016D', Adapter.replies['016D']))
        self.assertTrue(recorder.has_mode01_data(0x0C, '010C', b'010C\r41 0C 1F 40\r>'))
        self.assertTrue(recorder.has_mode01_data(0xFF, '01FF', b'41 FF 01\r>'))
        invalid = [
            (0x0C, b'41 0C 1F\r>'),
            (0x0D, b'41 0C 1F 40\r>'),
            (0xA6, b'41 A6 FF FF FF FF\r>'),
            (0xA6, b'41 A6 00\r>'),
            (0x6D, b'00D\r0: 41 6D 1B 01 90 00\r>'),
            (0x6D, b'00D\r0: 41 6D 1B 01 90 00\r2: 21 00 01 90 00 19 00\r>'),
            (0x6D, b'00D\r0: 41 6D 1B 01 90\r1: 21 00 01 90 00 19 00\r>'),
            (0x9D, b'7F 01 12\r>'),
            (0x9D, b'NO DATA\r>'),
        ]
        for pid, reply in invalid:
            with self.subTest(pid=pid, reply=reply):
                self.assertFalse(recorder.has_mode01_data(pid, f'01{pid:02X}', reply))


if __name__ == '__main__':
    unittest.main()
