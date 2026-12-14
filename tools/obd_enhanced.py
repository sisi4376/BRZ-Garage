"""Read-only BRZ multi-module diagnostic candidates; support must be probed on the car.

Derived from OBDb/Subaru-BRZ (CC BY-SA 4.0), snapshot supplied by the user:
https://github.com/OBDb/Subaru-BRZ/blob/8f1616c0cd2e4f7955d9fa169dcc499755716962/signalsets/v3/default.json
This subset stores request identities and minimum data lengths, not decoders.
The snapshot omits a response ID for 7A2/221135 and 221136. These research
candidates use the same inferred 7AA response filter as the other 7A2 requests.
"""
from dataclasses import dataclass
import re


@dataclass(frozen=True)
class DiagnosticRequest:
    header: str
    response_header: str
    command: str
    min_data_bytes: int = 1

    def fields(self):
        return dict(header=self.header, response_header=self.response_header, command=self.command,
                    **({'extended_address': '2A'} if self.header == '750' else {}))


# Command[:minimum payload bytes]. 74E is an unverified filter for 746.
# Include same-platform 7B0/2121,2141 and ScanGauge TPMS Method 2 candidates.
_MODULES = (
    ('7E0', '7E8', '2101:29 2121:2 2151:10 220005 22002F 22101E:2 2210A3 2210E5:2 2210E7 2210EC 2210ED 221155 2211BE 2211BF 22122F 221233 221275 221276 221277 221278 221279 221289:2 22128A:2 22128B:2 22128C 22128D 22128E:2 22128F 221290 221291 221292 221295 221298:2 221299 2212CE 2212D1 221352 221353 221354 221355 221357:2 221358:2 221359:2 22135A:2'),
    ('7E1', '7E9', '221067 2211CB:2'),
    ('7A2', '7AA', '220005 220023:2 2210A1 2210A4 2210A5:2 2210A6 2210AB 2210AE 2210B1 2210B2 2210B3 2210B4 2210B5 2210B6 2210B7 2210BE 2210DE 2210E3 2210E5:2 2210E6:2 2210E8 2210E9 2210EE 2210EF 22110B 22110C 22110D 22110E 221118 22111B 22111C 22111F 221121:2 22112C 221135 221136 22114B 221155 2211D0 22122F 221230 221231 221232 221233 221234 22124A 22124C 221251 22129C:2 2212ED:2 221314:2 221315:2 221316:2 221317:2 221321:2 221322:4 221323:2 221324:2 22307A'),
    ('7A3', '7AB', '2210C8 2210CB 2210D2'),
    ('7B0', '7B8', '2103:4 2121 2141 2147:5 221024:2 221025:2 221026:2 221027:2 221029:2'),
    ('7C0', '7C8', '2129'),
    ('753', '75B', '221022:4 221028:12'),
    ('746', '74E', '221032'),
    ('750', '758', '2115:5 2116:5 211A 2130:5 2138 2190'),
)
ENHANCED_REQUESTS = tuple(
    DiagnosticRequest(tx, rx, cmd, int(size or 1))
    for tx, rx, entries in _MODULES
    for item in entries.split()
    for cmd, _, size in [item.partition(':')]
)

# Read once only. The experimental 22 pages never suppress a known request.
INFO = '0900 0904 0906 0908 090A 03 07 0A 020000 020200'.split()
ENGINE_TESTS = '0600 0620 0640 0660 0680 06A0 0601 0602 0621 0635 0636 063C 063D 0641 0642 06A1 06A2 06A3 06A4 06A5 06B2 026500 026D00 027A00 027C00 029F00'.split()
TCM_STANDARD = '0100 0101 0105 010C 010D 011C 011F 0121 0130 0131 0141 0142 014D 014E 01A4'.split()
PAGES = {
    '7E0': '221000 2210A0 221220 221280 221340'.split(),
    '7A2': '221000 221020 221040 221060 221080 2210A0 2210C0 2210E0 221100 221120 221140 2211C0 221200 221220 221240 221280 2212E0 221300 221320 221340'.split(),
    '7A3': '221000 2210C0 221100'.split(),
}


def responding_ecus(response):
    """Only complete ATH1 single-frame 4100 replies identify physical targets."""
    found = set()
    for line in response.decode('ascii', errors='replace').replace('>', '').splitlines():
        match = re.fullmatch(r'(7E[89A-F])064100[0-9A-F]{8}(?:[0-9A-F]{2})?',
                             ''.join(line.upper().split()))
        if match:
            found.add(match[1])
    return sorted(found)


def module_commands(header, response_header):
    # Disable the old custom flow control before replacing every module setting.
    return ('ATFCSM0', 'ATSH' + header, 'ATCRA' + response_header,
            'ATFCSH' + header, 'ATFCSD2A300000' if header == '750' else 'ATFCSD300000', 'ATFCSM1')


def has_enhanced_data(request, response):
    """Validate complete ATH0/CAF1 positive data for this DID, without decoding."""
    lines = [line.strip() for line in response.decode('ascii', errors='replace')
             .replace('>', '').splitlines() if line.strip()]
    lines = [line for line in lines if ''.join(line.upper().split()) != request.command]
    prefix = bytes.fromhex(('61' if request.command.startswith('21') else '62') + request.command[2:])
    capacity_cf = 6 if request.header == '750' else 7
    for index, line in enumerate(lines):
        try:
            if re.fullmatch(r'[0-9A-Fa-f]{3}', line):
                length = int(line, 16)
                if not len(prefix) + request.min_data_bytes <= length <= 0xFFF:
                    continue
                count = 1 + length // capacity_cf
                frames = lines[index + 1:index + 1 + count]
                if len(frames) != count:
                    continue
                data = bytearray()
                for row, frame in enumerate(frames):
                    if not frame.upper().startswith(f'{row:X}:'):
                        raise ValueError('Out-of-order frame')
                    chunk = bytes.fromhex(frame.split(':', 1)[1])
                    capacity = capacity_cf - 1 if row == 0 else capacity_cf
                    used = min(length - len(data), capacity)
                    if not used <= len(chunk) <= capacity:
                        raise ValueError('Incomplete frame')
                    data.extend(chunk[:used])
                if len(data) != length:
                    continue
            else:
                data = bytes.fromhex(line)
            if len(data) >= len(prefix) + request.min_data_bytes and data.startswith(prefix):
                return True
        except ValueError:
            continue
    return False
