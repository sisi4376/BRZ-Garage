"""Read-only drift check. A changed Android baseline requires a new parity review, not an automatic baseline refresh."""
import os,json,hashlib,sys
from pathlib import Path
root=Path(__file__).resolve().parents[1]
android=Path(os.environ.get('BRZ_ANDROID_REFERENCE_ROOT',root.parent))
baseline=json.loads((root/'tests/reference/android-current-parity.json').read_text(encoding='utf-8'))
def matches(path, digest):
 if not path.is_file():
  return False
 data=path.read_bytes()
 if hashlib.sha256(data).hexdigest()==digest:
  return True
 if path.suffix not in {'.kt','.kts','.js','.mjs','.html','.json','.css'}:
  return False
 # Git checkouts on Windows and Linux can differ only in text line endings.
 lf=data.replace(b'\r\n',b'\n')
 return any(hashlib.sha256(form).hexdigest()==digest for form in (lf,lf.replace(b'\n',b'\r\n')))

changed=[name for name,digest in baseline['files'].items() if not matches(android/name,digest)]
sources=android/'android_app/app/src/main/java/com/brz/gauge/trips'
changed.extend(p.relative_to(android).as_posix() for p in sources.rglob('*.kt')
               if p.relative_to(android).as_posix() not in baseline['files'])
if changed:
 print('Android changed since the reviewed '+baseline['android']+' baseline; review Harmony parity for:')
 print('\n'.join(changed));sys.exit(1)
print('PASS Android '+baseline['android']+' reviewed source baseline ('+str(len(baseline['files']))+' files)')
