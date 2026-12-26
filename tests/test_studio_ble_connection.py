"""Run production BleCapture with deterministic GATT callbacks, without a phone."""
from pathlib import Path
import os
import re
import subprocess
import tempfile
import unittest
import json

ROOT=Path(__file__).resolve().parents[1]

class StudioBleConnectionTest(unittest.TestCase):
    def test_gatt_connection_path(self):
        java=ROOT/'.toolchains/jdk17/bin/java.exe'
        maven=ROOT/'.toolchains/local-maven'
        artifacts=['org/jetbrains/kotlin/kotlin-compiler-embeddable/2.2.10',
            'org/jetbrains/kotlin/kotlin-stdlib/2.2.10','org/jetbrains/kotlin/kotlin-script-runtime/2.2.10',
            'org/jetbrains/kotlin/kotlin-reflect/1.6.10','org/jetbrains/kotlin/kotlin-daemon-embeddable/2.2.10',
            'org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.0']
        jars=[str(p) for a in artifacts for p in (maven/a).rglob('*.jar')]
        jars += [str(ROOT/'.toolchains/gradle9.5/lib/annotations-24.0.1.jar'),str(ROOT/'.toolchains/obd-studio-test/json-20250517.jar')]
        cp=os.pathsep.join(jars);source=ROOT/'android_app/obd_studio/src/main/java/com/brz/obdstudio'
        with tempfile.TemporaryDirectory(prefix='studio-ble-') as temp:
            folder=Path(temp)
            code=(source/'BleCapture.kt').read_text(encoding='utf-8')
            code=re.sub(r'^import android\..*\n','',code,flags=re.M)
            (folder/'BleCapture.kt').write_text(code,encoding='utf-8')
            result=subprocess.run([str(java),'-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',cp,'-d',str(folder/'classes'),str(folder/'BleCapture.kt'),str(source/'BleChannelPolicy.kt'),str(source/'StudioCrashLog.kt'),str(source/'Protocol.kt'),str(source/'Storage.kt'),str(ROOT/'tests/studio_ble_connection_fixture.kt')],capture_output=True,text=True,encoding='utf-8',errors='replace')
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            result=subprocess.run([str(java),'-cp',str(folder/'classes')+os.pathsep+cp,'com.brz.obdstudio.Studio_ble_connection_fixtureKt',temp],capture_output=True,text=True,encoding='utf-8',errors='replace')
            self.assertEqual(result.returncode,0,result.stdout+result.stderr);print(result.stdout.strip())
            rows=[json.loads(s) for s in (folder/'retry.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertTrue(any(r['kind']=='ble_event' and r.get('stage')=='connect_failed' and r['status']==133 for r in rows))
            rows=[json.loads(s) for s in (folder/'write-error.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertFalse(next(r for r in rows if r['kind']=='reply')['complete'])
            rows=[json.loads(s) for s in (folder/'forester.jsonl').read_text(encoding='utf-8').splitlines()]
            pairs=lambda records: [(r['header'],r['command']) for r in records]
            standard=pairs(r for r in rows if r['kind']=='reply' and r['phase'] in ('probe','discovery','ecu_probe'))
            self.assertCountEqual(standard,[(f'7E{n}',f'01{pid:02X}') for n in range(8) for pid in range(256)])
            enhanced=pairs(r for r in rows if r['kind']=='reply' and r['phase']=='enhanced_probe')
            self.assertEqual(len(enhanced),197)
            self.assertFalse(any(r.get('phase')=='bitmap_probe' or r['kind'].startswith('bitmap_probe_') for r in rows))
            self.assertEqual(len(set(enhanced)),197)
            self.assertEqual([sum(h==addr for h,c in enhanced) for addr in ['7A2','7A3','7E6','7E7','750']],[89,17,14,12,6])
            self.assertEqual(sum(r.get('phase')=='snapshot' for r in rows if r['kind']=='reply'),134)
            plan=next(r for r in rows if r['kind']=='poll_plan')
            self.assertCountEqual(pairs(plan['requests']),[('7E0','010D'),('7E1','010D'),('7E5','01FF'),
                ('7E6','019A'),('7E6','221055'),('7E7','221077'),('7A3','22113E')])
            self.assertIn('221028',[r['command'] for r in next(r for r in rows if r['kind']=='enhanced_probe_end')['valid']])
            for name in ('write-fallback','notify-fallback'):
                rows=[json.loads(s) for s in (folder/(name+'.jsonl')).read_text(encoding='utf-8').splitlines()]
                self.assertEqual([r['probe'] for r in rows if r['kind']=='transport'],[1,2])
                self.assertTrue(any(r.get('stage')=='handshake_failed' for r in rows))
            rows=[json.loads(s) for s in (folder/'probe-all.jsonl').read_text(encoding='utf-8').splitlines()]
            probe=[r for r in rows if r['kind']=='reply' and r['phase'] in ('probe','discovery') and r['command'].startswith('01')]
            self.assertEqual([r['command'] for r in probe], [f'01{pid:02X}' for pid in range(256)])
            self.assertTrue(all(r['complete'] for r in probe))
            self.assertEqual(bytes.fromhex(probe[5]['hex']), b'NO DATA\r>')
            result=next(r for r in rows if r['kind']=='pid_probe_end')
            self.assertEqual(result['tested'], 256)
            self.assertEqual(result['valid'], ['010C', '016D', '01FF'])
            self.assertEqual(next(r for r in rows if r['kind']=='poll_plan')['commands'], result['valid'])
            rows=[json.loads(s) for s in (folder/'manual-probe-all.jsonl').read_text(encoding='utf-8').splitlines()]
            probe=[r for r in rows if r['kind']=='reply' and r['phase'] in ('probe','discovery') and r['command'].startswith('01')]
            self.assertEqual([r['command'] for r in probe], [f'01{pid:02X}' for pid in range(256)])
            self.assertEqual(bytes.fromhex(probe[0x23]['hex']), b'7F 01 12\r>')
            result=next(r for r in rows if r['kind']=='pid_probe_end')
            self.assertEqual(result['valid'], ['010C', '019D', '01A6'])
            self.assertEqual(next(r for r in rows if r['kind']=='poll_plan')['commands'], ['010C', '019D', '01A6', '2210E7'])
            polled=[r for r in rows if r['kind']=='reply' and r['phase']=='poll']
            self.assertTrue(polled)
            self.assertTrue(all(r['command'] in ['010C', '019D', '01A6', '2210E7'] for r in polled))
            for name in ('empty-probe-all','cancel-probe-all'):
                rows=[json.loads(s) for s in (folder/(name+'.jsonl')).read_text(encoding='utf-8').splitlines()]
                self.assertFalse(any(r['kind']=='poll_plan' for r in rows))
                self.assertFalse(any(r['kind']=='reply' and r['phase']=='poll' for r in rows))
            self.assertFalse(any(r['kind']=='pid_probe_end' for r in rows))
            rows=[json.loads(s) for s in (folder/'extra-only-probe-all.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertEqual(next(r for r in rows if r['kind']=='pid_probe_end')['valid'], [])
            self.assertEqual(next(r for r in rows if r['kind']=='poll_plan')['commands'], ['2210E7'])
            self.assertTrue(any(r['kind']=='reply' and r['command']=='2210E7' and r['phase']=='poll' for r in rows))
            rows=[json.loads(s) for s in (folder/'enhanced-all.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertEqual(next(r for r in rows if r['kind']=='ecu_discovery')['response_ids'], ['7E8','7EA'])
            self.assertEqual(next(r for r in rows if r['kind']=='ecu_probe_end')['targets'], ['7E1','7E2'])
            summary = next(r for r in rows if r['kind']=='probe_summary')
            self.assertEqual(summary['by_header']['7E1'],268)
            self.assertEqual(summary['by_header']['7E2'],266)
            self.assertEqual(summary['total'],sum(1 for r in rows if r['kind']=='reply'
                                                  and r['phase']!='poll' and not r['command'].startswith('AT')))
            probe=[r for r in rows if r['kind']=='reply' and r['phase']=='enhanced_probe']
            self.assertEqual(len(probe),127)
            self.assertEqual(len({(r['header'],r['command']) for r in probe}),127)
            self.assertEqual([r['header'] for r in probe], ['7E0']*44+['7E1']*2+['7A2']*59+['7A3']*3+
                             ['7B0']*9+['7C0']+['753']*2+['746']+['750']*6)
            at=[r for r in probe if r['header']=='7A3']
            self.assertEqual([r['command'] for r in at], ['2210C8','2210CB','2210D2'])
            self.assertEqual(bytes.fromhex(at[0]['hex']), b'7F 22 31\r>')
            self.assertEqual(bytes.fromhex(at[-1]['hex']), b'NO DATA\r>')
            result=next(r for r in rows if r['kind']=='enhanced_probe_end')
            self.assertEqual(result['tested'],127)
            valid=[('7E0','22122F'),('7A2','2210A6'),('7A2','22122F'),('7A2','221322'),('7A3','2210CB'),
                   ('7B0','221024'),('7C0','2129'),('750','2116')]
            self.assertEqual([(r['header'],r['command']) for r in result['valid']],valid)
            plan=next(r for r in rows if r['kind']=='poll_plan')
            planned=[('7E0','010C')]+valid[:-1]+[('7E1','010D'),('7E2','01FF'),valid[-1]]
            self.assertEqual([(r['header'],r['command']) for r in plan['requests']],planned)
            self.assertEqual(plan['commands'],[c for h,c in planned])
            polled=[r for r in rows if r['kind']=='reply' and r['phase']=='poll']
            self.assertEqual({(r['header'],r['command']) for r in polled},set(planned))
            self.assertGreaterEqual(len(polled),2*len(planned))
            selected=[r['header'] for r in rows if r['kind']=='module_selected']
            self.assertTrue({'7E0','7E1','7E2','7A2','7A3','7B0','7C0','750','753','746'} <= set(selected))
            self.assertTrue(any(r.get('command')=='ATCERF1' for r in rows))
            for r in rows:
                if r['kind'] in ('tx','reply') and not r['command'].startswith('AT') and r['header']!='7DF':
                    self.assertEqual(r['response_filter'],f"{int(r['header'],16)+8:03X}")
            self.assertFalse(any(r.get('command','').startswith('ATMA') for r in rows))
            rows=[json.loads(s) for s in (folder/'enhanced-only.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertEqual(next(r for r in rows if r['kind']=='pid_probe_end')['valid'],[])
            plan=next(r for r in rows if r['kind']=='poll_plan')
            self.assertEqual([(r['header'],r['command']) for r in plan['requests']],[('7A2','22122F')])
            self.assertTrue(any(r['kind']=='reply' and r['phase']=='poll' and r['header']=='7A2' for r in rows))
            rows=[json.loads(s) for s in (folder/'bitmap-brz.jsonl').read_text(encoding='utf-8').splitlines()]
            replies=[r for r in rows if r['kind']=='reply']
            fixed=[r for r in replies if r['phase']=='enhanced_probe']
            self.assertEqual(len(fixed),127)
            pages=[r for r in replies if r['phase']=='snapshot' and r['header']=='7A2']
            self.assertEqual(len(pages),20)
            declared=set()
            for page in pages:
                mask=bytes.fromhex(page['hex']).decode().split()[2]
                for offset,bit in enumerate(f'{int(mask,16):032b}'[:-1],1):
                    if bit=='1':
                        declared.add(f"22{int(page['command'][2:],16)+offset:04X}")
            self.assertEqual(len(declared),150)
            expected=sorted(declared-{r['command'] for r in fixed if r['header']=='7A2'})
            self.assertEqual(len(expected),114)
            self.assertEqual(next(r for r in rows if r['kind']=='bitmap_probe_start')['commands'],expected)
            extra=[r for r in replies if r['phase']=='bitmap_probe']
            self.assertEqual([r['command'] for r in extra],expected)
            self.assertTrue(all(r['header']=='7A2' and r['response_filter']=='7AA' and r['complete'] for r in extra))
            self.assertEqual(extra[2]['hex'], b'7F 22 31\r>'.hex())
            self.assertEqual(extra[5]['hex'], b'NO DATA\r>'.hex())
            result=next(r for r in rows if r['kind']=='bitmap_probe_end')
            self.assertEqual(result['tested'],114)
            self.assertEqual(pairs(result['valid']),[('7A2',c) for c in ('221001','22122E','22133F')])
            plan=next(r for r in rows if r['kind']=='poll_plan')
            self.assertEqual(pairs(plan['requests']),[('7E0','010C'),('7A2','22122F')]+pairs(result['valid']))
            self.assertEqual(set(pairs(r for r in replies if r['phase']=='poll')),set(pairs(plan['requests'])))
            self.assertEqual(next(r for r in rows if r['kind']=='probe_summary')['by_header']['7A2'],193)
            rows=[json.loads(s) for s in (folder/'bitmap-manual.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertEqual(next(r for r in rows if r['kind']=='bitmap_probe_start')['commands'],['22122E'])
            self.assertEqual(next(r for r in rows if r['kind']=='poll_plan')['commands'],['22122E'])
            for name in ('enhanced-timeout','enhanced-cancel'):
                rows=[json.loads(s) for s in (folder/(name+'.jsonl')).read_text(encoding='utf-8').splitlines()]
                self.assertFalse(any(r['kind'] in ('enhanced_probe_end','poll_plan') for r in rows))
                last=next(r for r in reversed(rows) if r['kind']=='reply')
                self.assertEqual((last['header'],last['command'],last['complete']),('7A2','220005',False))
                self.assertEqual(rows[-1]['kind'],'end')
            for rejected in ('ATCRA7AA','ATFCSH7A2','ATFCSD300000','ATFCSM1'):
                rows=[json.loads(s) for s in (folder/f'rejected-{rejected}.jsonl').read_text(encoding='utf-8').splitlines()]
                self.assertFalse(any(r['kind']=='poll_plan' for r in rows))
                self.assertEqual(next(r for r in reversed(rows) if r['kind']=='tx')['command'],rejected)
            rows=[json.loads(s) for s in (folder/'crashes/last-app-crash.jsonl').read_text(encoding='utf-8').splitlines()]
            self.assertEqual([r['kind'] for r in rows],['session','app_crash','end'])
            self.assertIn('IllegalArgumentException',rows[1]['stack'])

if __name__=='__main__':unittest.main()
