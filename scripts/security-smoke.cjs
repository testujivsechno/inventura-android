const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const vm = require('node:vm');
const assets = path.resolve(__dirname, '../app/src/main/assets');
const xlsxPath = path.join(assets, 'xlsx.full.min.js');
const zxingPath = path.join(assets, 'zxing.min.js');
const html = fs.readFileSync(path.join(assets, 'inventura.html'), 'utf8');
for (const [file, hash] of [
  ['xlsx.full.min.js','cc015130aa8521e7f088f88898eba949ccdcbfb38df0bd129b44b7273c3a6f41'],
  ['zxing.min.js','3ede94153fb0c5b67a12d7adff6decd827c2b22714fdc6faecf27a8f20937ea6']
]) {
  const b = fs.readFileSync(path.join(assets, file));
  assert.equal(crypto.createHash('sha256').update(b).digest('hex'), hash);
  assert.ok(html.includes('src="' + file + '" integrity="sha256-' + Buffer.from(hash,'hex').toString('base64') + '"'));
}
assert.ok(!/cdn\.jsdelivr|cdnjs\.cloudflare/.test(html));
for (const m of html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)) {
  if (m[1].trim()) new vm.Script(m[1], {filename:'inventura-inline.js'});
}
const x = require(xlsxPath);
assert.equal(x.version,'0.20.3');
const data = [['Majetkové číslo','Popis'],['000123456','Žluťoučký kůň']];
const w = x.utils.book_new();
x.utils.book_append_sheet(w,x.utils.aoa_to_sheet(data),'Inventory');
for (const bookType of ['xlsx','xlsm']) {
  const result = x.read(x.write(w,{bookType,type:'buffer'}),{type:'buffer'});
  assert.deepEqual(x.utils.sheet_to_json(result.Sheets.Inventory,{header:1}),data);
}
const z = require(zxingPath);
for (const key of ['MultiFormatReader','BinaryBitmap','HybridBinarizer','HTMLCanvasElementLuminanceSource','DecodeHintType','BarcodeFormat']) assert.ok(z[key],key);
const manifest = fs.readFileSync(path.resolve(assets,'../AndroidManifest.xml'),'utf8');
assert.ok(!manifest.includes('android.permission.INTERNET'));
assert.ok(manifest.includes('android:allowBackup="false"'));
assert.ok(fs.existsSync(path.join(assets,'THIRD-PARTY-NOTICES.txt')));
console.log('PASS: hashes, local script references, JavaScript syntax, Excel round trips, ZXing API, manifest and notices.');
