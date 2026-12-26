const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs'), path = require('node:path');
const {syncArtwork, ART_ID} = require('../test-output/core/TpmsArtwork');
const {crc32} = require('../test-output/core/Archive');
const pixels = Uint8Array.from({length:37456},(_,i)=>i*37);

function gauge(capacity) {
  const status = Buffer.alloc(10);
  status.set([1,1,0,0]);
  status.writeUInt16LE(capacity,8);
  const received = Buffer.alloc(pixels.length), packets = [];
  let offset = 0, checksum = 0, committing = false, negotiated = 0;
  return {packets, status, has:id=>id===ART_ID,
    async read(id) {
      assert.equal(id,19);
      if (committing) {
        committing = false;
        return Uint8Array.of(1,1,1,0,0,0,0,0,20,0);
      }
      return status;
    },
    async write(id,bytes) {
      assert.equal(id,19);
      const b = Buffer.from(bytes);
      assert.ok(b.length<=capacity);
      packets.push(Buffer.from([b.length]),b);
      assert.equal(b[1],1);
      if(b[0]===1) {
        assert.equal(b.readUInt16LE(2),pixels.length);
        checksum=b.readUInt32LE(4);
        return;
      }
      assert.equal(b[0],2);
      assert.equal(b.readUInt16LE(2),offset);
      offset+=b.copy(received,offset,4);
      if(offset===pixels.length){
        assert.equal(crc32(received),checksum);
        assert.deepEqual(received,Buffer.from(pixels));
        committing=true;
        status[2]=2;
        status.writeUInt32LE(checksum,4);
      }
    },
    request:()=>negotiated++, mtuRequests:()=>negotiated};
}
for(const capacity of [20,244])test('TPMS identical Android/Harmony packets, commit and no repeat at '+capacity, async()=>{
  const g=gauge(capacity);
  assert.ok(await syncArtwork(g,'ZC6',pixels,g.request,()=>true));
  assert.deepEqual(Buffer.concat(g.packets),fs.readFileSync(path.join(__dirname,'../test-output/android-art-'+capacity+'.bin')));
  g.packets.length=0;
  assert.ok(await syncArtwork(g,'ZC6',pixels,g.request,()=>true));
  assert.equal(g.packets.length,0);
  assert.equal(g.mtuRequests(),capacity===20?1:0);
});
test('TPMS old gauge, mismatched vehicle and interrupted transfer',async()=>{
  const g=gauge(244);
  assert.equal(await syncArtwork({has:()=>false},'ZC6',pixels,g.request,()=>true),false);
  assert.equal(await syncArtwork(g,'ZD8',pixels,g.request,()=>true),false);
  assert.equal(g.packets.length,0);
  assert.equal(await syncArtwork(g,'ZC6',pixels,g.request,()=>g.packets.length<6),false);
  assert.equal(g.status[2],0);
});
