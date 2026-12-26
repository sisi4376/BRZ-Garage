import sys
import unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'tools/obd-studio'))
from obd_gauge_poll import Zd8Poll, GaugePoll, split_group
from obd_telemetry import TripMetrics
from obd_recorder import ElmConnection
from unittest.mock import AsyncMock, call


class GaugeTpmsTests(unittest.IsolatedAsyncioTestCase):
    async def test_select_filter_and_return_to_engine(self):
        for filter_reply in (b'OK\r>', b'?\r>'):
            elm = AsyncMock()
            replies = [b'OK\r>', filter_reply]
            calls = [call('ATSH753', 'module'), call('ATCRA75B', 'module')]
            if filter_reply.startswith(b'OK'):
                replies += [b'OK\r>', b'NO DATA\r>', b'OK\r>', b'OK\r>']
                calls += [call('ATST64', 'module'), call('221022', 'poll'),
                          call('ATST0A', 'module'), call('ATCRA', 'module')]
            elm.query.side_effect = replies + [b'OK\r>']
            await ElmConnection.query_gauge_tpms(elm, '221022')
            self.assertEqual(elm.query.await_args_list, calls + [call('ATSH7E0', 'module')])


    async def test_extended_temperature_restores_flow_control(self):
        elm = AsyncMock()
        elm.query.return_value = b'OK\r>'
        await ElmConnection.query_gauge_tpms(elm, '2116')
        self.assertEqual([c.args[0] for c in elm.query.await_args_list],
            'ATSH750 ATCRA758 ATST96 ATFCSH750 ATFCSD2A300000 ATFCSM1 ATCEA2A ATCER2A '
            '2116 ATCERF1 ATCEA ATFCSM0 ATST0A ATCRA ATSH7E0'.split())


class GaugePollTests(unittest.TestCase):
    def test_pressure_fallback_is_only_on_next_pressure_turn(self):
        for mode, expected in [('zc6-at', ['2115', '2130', '2130']), ('zd8-mt',['221022','2115','2115'])]:
            poll = GaugePoll(mode)
            for i, cmd in enumerate(expected):
                for _ in range(15):
                    poll.commands(0)
                self.assertEqual(poll.commands(0)[-1], cmd)
                poll.observe(cmd, b'NO DATA\r>' if i == 0 else ('61' + cmd[2:] + 'A8A9AAAB00>').encode())
                poll.commands(0)
                self.assertEqual(poll.commands(0)[-1], '2116')

    def test_two_groups_and_full_rotation(self):
        for mode in ('zd8-mt', 'zd8-at', 'zc6-mt', 'zc6-at'):
            poll = GaugePoll(mode)
            items = ('0F','05','5C','42','2F','5E','40')
            items += ('221022' if mode.startswith('zd8') else '2115', '2116')
            for slow in items * 2:
                self.assertEqual(poll.commands(0), ['010C0D10110403'])
                if slow in ('221022', '2115', '2116'):
                    expected = ['010C0D10440E',slow]
                elif slow == '40':
                    expected = ['010C0D10440E','0140']
                elif slow == '5C' and mode.startswith('zc6'):
                    expected = ['010C0D10440E','2101']
                else:
                    expected = ['010C0D10440E' + slow]
                self.assertEqual(poll.commands(0), expected)

    def test_group_failure_is_local_and_support_replaces_status(self):
        poll = Zd8Poll()
        poll.observe('0100', b'41 00 00 00 00 00\r>')
        for _ in range(2):
            cmd, = poll.commands(1)
            self.assertEqual(cmd,'010C0D10110444')
            poll.observe(cmd,b'NO DATA\r>')
            self.assertTrue(poll.commands(1)[0].startswith('010C0D10440E'))
        self.assertEqual(poll.commands(1), ['010C','010D','0110','0111','0104','0144'])
        self.assertEqual(len(poll.commands(1)),1)

    def test_numbered_reply_and_invalid_frames(self):
        cmd = '010C0D10440E0F'
        raw = '010\r0: 41 0C 0C 80 0D 20\r1: 10 01 F4 44 80 00 0E\r2: 7F 0F 44\r>'
        self.assertEqual(split_group(cmd,raw)['010E'], '41 0E 7F\r')
        for invalid in (raw.replace('1:', '2:'),raw.replace('010\r','011\r'), '41 0E 80 0E 80','41 44 01','41 03 00 00'):
            self.assertEqual(split_group(cmd,invalid),{})
        self.assertEqual(set(split_group(cmd,'41 0E 80 0D 00')), {'010D','010E'})

    def test_full_inspection_hold_has_no_age_limit(self):
        trip = TripMetrics(None)
        trip.update('010D', 60, 0)
        trip.update('010C', 2000, 0)
        trip.update('0110', 6*745*14.7/3600, 0)
        trip.advance(60)
        self.assertAlmostEqual(trip.distance_km, 1)
        self.assertAlmostEqual(trip.fuel_l, .1)
        self.assertAlmostEqual(trip.snapshot()['instant'], 10)

