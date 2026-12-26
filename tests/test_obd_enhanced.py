"""Exercise actual BLE capture, module changes, raw logs and replay isolation."""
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
from obd_enhanced import DiagnosticRequest, ENHANCED_REQUESTS, has_enhanced_data, module_commands


class Clock:
    now = 0.0

    def monotonic(self):
        return self.now


class Adapter:
    clock = None
    reject = None
    fail = None
    cancel = False
    replies = {
        ('7E0', '010C'): b'41 0C 1F 40\r>',
        ('7E0', '22122F'): b'62 12 2F 01\r>',
        ('7A2', '22122F'): b'62 12 2F FF\r>',
        # Deliberately longer positive response; complete raw data is retained.
        ('7A2', '221322'): b'009\r0: 62 13 22 00 01 02\r1: 03 04 05\r>',
        ('7A2', '221321'): b'62 13 21 01\r>',  # Too short for 2-byte field.
        ('7A2', '221233'): b'62 12 2F FF\r>',  # Wrong DID.
        ('7A3', '2210CB'): b'62 10 CB 20\r>',
        ('7A3', '2210D2'): b'62 10 D2 64\r>',
        ('7A3', '2210C8'): b'7F 22 31\r>',
    }

    def __init__(self, *args, **kwargs):
        self.is_connected = True
        self.cea = self.cer = self.headers = False
        self.header, self.rx, self.fc_header, self.fc_data = '7E0', None, None, None
        self.fc_mode, self.caf, self.cfc = 0, False, False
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
        if command == self.reject:
            self.callback(None, b'?\r>')
            return
        if (self.header, command) == self.fail:
            self.callback(None, b'62 12')
            if self.cancel:
                asyncio.get_running_loop().call_soon(asyncio.current_task().cancel)
            return
        if command.startswith('AT'):
            if command in ('ATH0', 'ATH1'):
                self.headers = command == 'ATH1'
            if command.startswith('ATCEA'):
                self.cea = command == 'ATCEA2A'
            if command.startswith('ATCER'):
                self.cer = command == 'ATCER2A'
            if command.startswith('ATSH'):
                self.header = command[4:]
            elif command.startswith('ATCRA'):
                self.rx = command[5:]
            elif command.startswith('ATFCSH'):
                self.fc_header = command[6:]
            elif command.startswith('ATFCSD'):
                self.fc_data = command[6:]
            elif command.startswith('ATFCSM'):
                self.fc_mode = int(command[-1])
            elif command == 'ATCAF1':
                self.caf = True
            elif command == 'ATCFC1':
                self.cfc = True
            result = b'OK\r>'
        elif self.header == '7DF':
            assert command == '0100' and self.headers and self.rx is None and not self.fc_mode
            result = self.replies.get(('7DF', '0100'), b'7E8 06 41 00 00 10 00 00 00\r>')
        else:
            expected = f'{int(self.header, 16)+8:03X}'
            assert not self.headers
            assert self.cea == self.cer == (self.header == '750')
            if not (self.caf and self.cfc and self.fc_mode == 1 and self.rx == expected
                    and self.fc_header == self.header and self.fc_data == ('2A300000' if self.header == '750' else '300000')):
                raise AssertionError(f'Diagnostic sent with incomplete module settings: {self.header}/{command}')
            result = self.replies.get((self.header, command), b'NO DATA\r>')
        for index in range(0, len(result), 5):
            self.callback(None, result[index:index + 5])


class EnhancedTests(unittest.IsolatedAsyncioTestCase):
    async def capture(self, folder, extras=None, duration=.8, interval=0, **config):
        clock = Clock()
        adapter = type('ConfiguredAdapter', (Adapter,), dict(clock=clock, **config))
        path = Path(folder) / 'capture.jsonl'
        args = SimpleNamespace(address='FAKE', output=path, profile='all',
            extra=['22122F', '22122F'] if extras is None else extras, duration=duration, interval=interval, verbose=False)
        real_sleep = asyncio.sleep
        connection = recorder.ElmConnection

        async def sleep(seconds):
            clock.now += seconds
            await real_sleep(0)

        with patch.dict(sys.modules, bleak=SimpleNamespace(BleakClient=adapter)), \
                patch.object(recorder, 'time', clock), \
                patch.object(recorder, 'ElmConnection', lambda *a: connection(*a, timeout=.02)), \
                patch.object(asyncio, 'sleep', sleep), contextlib.redirect_stdout(io.StringIO()):
            await recorder.capture(args)
        return self.rows(folder)

    @staticmethod
    def rows(folder):
        return [json.loads(line) for line in (Path(folder) / 'capture.jsonl').read_text(encoding='utf-8').splitlines()]

    async def test_all_modules_probe_valid_poll_restore_and_replay(self):
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.capture(folder)
            probe = [r for r in rows if r['kind'] == 'reply' and r['phase'] == 'enhanced_probe']
            self.assertEqual([(r['header'], r['command']) for r in probe],
                             [(r.header, r.command) for r in ENHANCED_REQUESTS])
            self.assertEqual(len(probe), 127)
            self.assertEqual(sum(r.header == '7A2' for r in ENHANCED_REQUESTS), 59)
            self.assertTrue(all(r['response_filter'] == f"{int(r['header'], 16)+8:03X}" for r in probe))
            self.assertTrue(all(r['complete'] for r in probe))
            self.assertTrue(any(bytes.fromhex(r['hex']) == b'7F 22 31\r>' for r in probe))
            self.assertTrue(any(bytes.fromhex(r['hex']) == b'NO DATA\r>' for r in probe))
            result = next(r for r in rows if r['kind'] == 'enhanced_probe_end')
            expected = [('7A2', '22122F'), ('7A2', '221322'), ('7A3', '2210CB'), ('7A3', '2210D2')]
            self.assertEqual([(r['header'], r['command']) for r in result['valid']], [('7E0', '22122F')] + expected)
            plan = next(r for r in rows if r['kind'] == 'poll_plan')
            self.assertEqual([(r['header'], r['command']) for r in plan['requests']],
                             [('7E0', '010C'), ('7E0', '22122F')] + expected)
            polls = [r for r in rows if r['kind'] == 'reply' and r['phase'] == 'poll']
            self.assertEqual(set((r['header'], r['command']) for r in polls),
                             {('7E0', '010C'), ('7E0', '22122F')} | set(expected))
            self.assertEqual(polls[0]['response_filter'], '7E8')
            self.assertGreaterEqual(plan['t'], probe[-1]['t'])
            self.assertGreaterEqual(rows[-1]['t'] - plan['t'], .8)
            tx = [r['command'] for r in rows if r['kind'] == 'tx']
            self.assertIn('ATST64', tx)
            self.assertNotIn('ATMA', tx)
            self.assertGreaterEqual(tx.count('ATSH7E0'), 3)
            data = recorder.ReplayData(Path(folder) / 'capture.jsonl')
            now = [0.0]
            replay = recorder.ReplayElm(data, clock=lambda: now[0])
            replay.command('ATE0')
            replay.command('010C')
            now[0] = polls[-1]['t'] - data.origin
            batch = replay.feed(b'ATSH7A2\r22122F\rATSH7E0\r22122F\rATSH7A3\r2210CB\r')
            self.assertEqual(batch[1][1], b'62 12 2F FF\r>')
            self.assertEqual(batch[3][1], b'62 12 2F 01\r>')
            self.assertEqual(batch[5][1], b'62 10 CB 20\r>')
            self.assertEqual([replay.reply_headers[i] for i in (1, 3, 5)], ['7A2', '7E0', '7A3'])
            for command in module_commands('7A2', '7AA'):
                self.assertIn(b'OK', replay.command(command))

    async def test_new_modules_discovery_and_no_snapshot_in_poll(self):
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.capture(folder, extras=[], replies={
                ('7DF', '0100'): b'7E806410000000000\r7EA 06 41 00 00 00 00 00 00\r7EB06410011\r>',
                ('7E0', '010C'): b'41 0C 00 00\r>',
                ('7E1', '010D'): b'41 0D 11\r>',
                ('7E2', '01FF'): b'41 FF 01\r>',
                ('7E0', '06A2'): b'46 A2 01 02 03\r>',
                ('7A2', '221220'): b'62 12 20 FF FF FF FF\r>',
                ('7B0', '221024'): b'62 10 24 03 48\r>',
                ('7B0', '221025'): b'62 10 25 00\r>',
                ('7B0', '2103'): b'61 03 01 02 03 04\r>',
                ('7C0', '2129'): b'61 29 52\r>',
                ('746', '221032'): b'62 10 32 22\r>',
                ('753', '221022'): b'62 10 22 22 22 22 22\r>',
                ('750', '2116'): b'007\r0: 61 16 3E 40 3D\r1: 3D 00\r>',
            })
            self.assertEqual(next(r for r in rows if r['kind']=='ecu_discovery')['response_ids'], ['7E8','7EA'])
            self.assertEqual(next(r for r in rows if r['kind']=='ecu_probe_end')['targets'], ['7E1','7E2'])
            summary = next(r for r in rows if r['kind']=='probe_summary')
            self.assertEqual(summary['by_header']['7E1'],268)
            self.assertEqual(summary['by_header']['7E2'],266)
            self.assertEqual(summary['total'],sum(1 for r in rows if r['kind']=='reply'
                                                  and r['phase']!='poll' and not r['command'].startswith('AT')))
            snapshots = [(r['header'], r['command']) for r in rows if r.get('phase')=='snapshot']
            self.assertIn(('7E0','06B2'), snapshots)
            self.assertIn(('7E1','090A'), snapshots)
            self.assertIn(('7A2','221220'), snapshots)
            self.assertFalse(any(c.startswith(('04','08')) for _,c in snapshots))
            expected = {('7E0','010C'),('7E1','010D'),('7E2','01FF'),('746','221032'),
                        ('7B0','2103'),('7B0','221024'),('7C0','2129'),('753','221022'),('750','2116')}
            self.assertEqual({(r['header'],r['command']) for r in rows if r.get('phase')=='poll'},expected)
            self.assertTrue(any(r.get('command')=='ATCERF1' for r in rows))
            self.assertFalse(has_enhanced_data(DiagnosticRequest('750','758','2116',5),
                                               b'007\r0: 61 16 3E 40 3D\r>'))

    async def test_full_duration_starts_after_slow_discovery_of_all_ecus(self):
        replies = {('7DF', '0100'): (''.join(f'7E{i:X} 06 41 00 00 00 00 00\r'
                                             for i in range(8, 16)) + '>').encode()}
        replies.update({(f'7E{i}', '010C'): b'41 0C 1F 40\r>' for i in range(8)})
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.capture(folder, extras=[], replies=replies, duration=600, interval=.39)
        summary = next(r for r in rows if r['kind']=='probe_summary')
        self.assertEqual(summary['total'], 1 + 8 * (256 + 10) + 26 + 28 + 127)
        plan = next(r for r in rows if r['kind']=='poll_plan')
        self.assertGreater(plan['t'], 600)
        self.assertEqual(plan['seconds'], 600)
        self.assertAlmostEqual(rows[-1]['t'] - plan['t'], 600, delta=.5)
        self.assertEqual({r['header'] for r in rows if r.get('phase')=='poll'},
                         {f'7E{i}' for i in range(8)})

    async def test_unsupported_tpms_does_not_cancel_other_modules(self):
        for command in ('ATFCSD2A300000','ATCEA2A','ATCER2A'):
            with self.subTest(command=command), tempfile.TemporaryDirectory() as folder:
                rows = await self.capture(folder, reject=command)
                self.assertEqual(next(r for r in rows if r['kind']=='module_skipped')['rejected'],command)
                self.assertEqual(next(r for r in rows if r['kind']=='enhanced_probe_end')['tested'],121)
                self.assertFalse(any(r.get('header')=='750' and r.get('phase')=='enhanced_probe' for r in rows))
                self.assertTrue(any(r.get('phase')=='poll' for r in rows))

    async def test_enhanced_only_response_can_be_recorded(self):
        with tempfile.TemporaryDirectory() as folder:
            rows = await self.capture(folder, extras=[], replies={('7A3', '2210CB'): b'62 10 CB 10\r>'})
            self.assertEqual(next(r for r in rows if r['kind'] == 'pid_probe_end')['valid'], [])
            plan = next(r for r in rows if r['kind'] == 'poll_plan')
            self.assertEqual(plan['requests'], [dict(header='7A3', response_header='7AB', command='2210CB')])
            self.assertTrue(any(r['kind'] == 'reply' and r['phase'] == 'poll' and r['header'] == '7A3' for r in rows))

    async def test_module_setting_rejection_stops_before_diagnostic(self):
        for command in ('ATCAF1', 'ATCFC1', 'ATFCSH7A2', 'ATCRA7AB'):
            with self.subTest(command=command), tempfile.TemporaryDirectory() as folder:
                with self.assertRaisesRegex(RuntimeError, 'rejected'):
                    await self.capture(folder, reject=command)
                rows = self.rows(folder)
                tx = [r['command'] for r in rows if r['kind'] == 'tx']
                self.assertEqual(tx[-1], command)
                self.assertFalse(any(r['kind'] == 'poll_plan' for r in rows))
                self.assertEqual(rows[-2]['kind'], 'stop')
                self.assertEqual(rows[-1]['kind'], 'end')

    async def test_timeout_and_cancel_during_enhanced_probe_keep_partial(self):
        for cancelled in (False, True):
            with self.subTest(cancelled=cancelled), tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(asyncio.CancelledError if cancelled else TimeoutError):
                    await self.capture(folder, fail=('7A2', '22122F'), cancel=cancelled)
                rows = self.rows(folder)
                replies = [r for r in rows if r['kind'] == 'reply']
                self.assertEqual(replies[-1]['header'], '7A2')
                self.assertEqual(replies[-1]['command'], '22122F')
                self.assertEqual(replies[-1]['response_filter'], '7AA')
                self.assertFalse(replies[-1]['complete'])
                self.assertEqual(bytes.fromhex(replies[-1]['hex']), b'62 12')
                self.assertFalse(any(r['kind'] in ('enhanced_probe_end', 'poll_plan') for r in rows))

    def test_complete_positive_did_validation(self):
        request = DiagnosticRequest('7A2', '7AA', '221322', 4)
        self.assertTrue(has_enhanced_data(request, Adapter.replies['7A2', '221322']))
        self.assertTrue(has_enhanced_data(request, b'22 13 22\r62 13 22 00 00 00 FF\r>'))
        for reply in (b'62 13 22 00 00 00\r>', b'62 13 23 00 00 00 00\r>', b'7F 22 31\r>',
                      b'NO DATA\r>', b'009\r0: 62 13 22 00 01 02\r>',
                      b'009\r0: 62 13 22 00 01 02\r2: 03 04 05\r>'):
            self.assertFalse(has_enhanced_data(request, reply), reply)


if __name__ == '__main__':
    unittest.main()
