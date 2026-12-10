"""Read-only BRZ 7A diagnostic candidates; support must be probed on the car.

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
        return dict(header=self.header, response_header=self.response_header, command=self.command)


_WIDE = set('0023 10A5 10E5 10E6 1121 129C 12ED 1314 1315 1316 1317 1321 1323 1324'.split())
ENHANCED_REQUESTS = tuple(
    DiagnosticRequest('7A2', '7AA', '22' + did, 4 if did == '1322' else 2 if did in _WIDE else 1)
    for did in ('0005 0023 10A1 10A4 10A5 10A6 10AB 10AE 10B1 10B2 10B3 10B4 10B5 10B6 '
                '10B7 10BE 10DE 10E3 10E5 10E6 10E8 10E9 10EE 10EF 110B 110C 110D 110E '
                '1118 111B 111C 111F 1121 112C 1135 1136 114B 1155 11D0 122F 1230 1231 '
                '1232 1233 1234 124A 124C 1251 129C 12ED 1314 1315 1316 1317 1321 1322 '
                '1323 1324 307A').split()
) + tuple(DiagnosticRequest('7A3', '7AB', '22' + did) for did in ('10C8', '10CB', '10D2'))


def module_commands(header, response_header):
    # Disable the old custom flow control before replacing every module setting.
    return ('ATFCSM0', 'ATSH' + header, 'ATCRA' + response_header,
            'ATFCSH' + header, 'ATFCSD300000', 'ATFCSM1')


def has_enhanced_data(request, response):
    """Validate complete ATH0/CAF1 positive data for this DID, without decoding."""
    lines = [line.strip() for line in response.decode('ascii', errors='replace')
             .replace('>', '').splitlines() if line.strip()]
    lines = [line for line in lines if ''.join(line.upper().split()) != request.command]
    prefix = bytes.fromhex('62' + request.command[2:])
    for index, line in enumerate(lines):
        try:
            if re.fullmatch(r'[0-9A-Fa-f]{3}', line):
                length = int(line, 16)
                if not 4 <= length <= 0xFFF:
                    continue
                count = 1 + length // 7
                frames = lines[index + 1:index + 1 + count]
                if len(frames) != count:
                    continue
                data = bytearray()
                for row, frame in enumerate(frames):
                    if not frame.upper().startswith(f'{row:X}:'):
                        raise ValueError('Out-of-order frame')
                    chunk = bytes.fromhex(frame.split(':', 1)[1])
                    capacity = 6 if row == 0 else 7
                    used = min(length - len(data), capacity)
                    if not used <= len(chunk) <= capacity:
                        raise ValueError('Incomplete frame')
                    data.extend(chunk[:used])
                if len(data) != length:
                    continue
            else:
                data = bytes.fromhex(line)
            if len(data) >= len(prefix) + request.min_data_bytes and data[:3] == prefix:
                return True
        except ValueError:
            continue
    return False
