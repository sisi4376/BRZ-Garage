const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require((process.env.DEVECO_HOME || 'C:/Program Files/Huawei/DevEco Studio') +
  '/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
const models = require('../test-output/core/Models');

function platform(name, modules) {
  const source = fs.readFileSync(path.join(__dirname, '../entry/src/main/ets/platform', name + '.ets'), 'utf8');
  const js = ts.transpileModule(source, {compilerOptions: {target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS}});
  const exports = {};
  vm.runInNewContext(js.outputText, {exports, require: id => {
    if (id in modules) return modules[id];
    return require('../test-output/core/' + path.basename(id));
  }});
  return exports;
}

test('driving and parking notifications reflect vehicle data; low fuel re-arms after refuelling', async () => {
  const gauge = 'AA:BB:CC:DD:EE:01';
  const snapshot = models.emptySnapshot(gauge);
  const vehicle = {epoch: 1800000000, rpm: 900, fuelPercent: 24, currentDuration: 3600, currentDistance: 12000, currentFuel: 800};
  let enabled = true;
  const published = [], cancelled = [], values = new Map();
  const modules = {
    '@kit.NotificationKit': {notificationManager: {isNotificationEnabled: async () => enabled,
      publish: async request => published.push(request), cancel: async id => cancelled.push(id)}},
    '@kit.AbilityKit': {wantAgent: {getWantAgent: async () => ({}), OperationType: {START_ABILITY: 1}, WantAgentFlags: {UPDATE_PRESENT_FLAG: 1}}},
    '@kit.ArkData': {preferences: {getPreferences: async () => ({
      get: async (key, fallback) => values.get(key) ?? fallback,
      put: async (key, value) => values.set(key, value), flush: async () => {}
    })}},
    './Repository': {repository: {automatic: () => true, consent: () => true, binding: () => gauge,
      snapshot: () => snapshot, vehicle: () => vehicle, currentTripSnapshotArchived: () => false}}
  };
  const service = platform('DrivingNotifications', modules).drivingNotifications;
  await service.update({}, true);
  assert.equal(published.filter(n => n.id === 87).length, 1);
  assert.match(published.at(-1).content.normal.text, /驾驶中 01:00.*12\.0 km/);
  await service.update({}, true);
  assert.equal(published.length, 2);
  await service.update({}, false);
  assert.match(published.at(-1).content.normal.text, /最近同步/);
  vehicle.fuelPercent = 25;
  await service.update({}, true);
  assert.ok(cancelled.includes(87));
  vehicle.fuelPercent = 10;
  enabled = false;
  await service.update({}, true);
  enabled = true;
  await service.update({}, true);
  assert.equal(published.filter(n => n.id === 87).length, 2);
  assert.equal(await service.waitingEnabled({}),true);
  await service.update({},false);
  await service.setWaitingEnabled({},false);
  assert.equal(cancelled.at(-1),86);
  const restarted=platform('DrivingNotifications', modules).drivingNotifications;
  assert.equal(await restarted.waitingEnabled({}),false);
  const count=published.length;
  await restarted.update({},false);
  assert.equal(published.length,count);
  await restarted.update({},true);
  assert.equal(published.at(-1).id,86);assert.equal(published.length,count+1);
  enabled=false;vehicle.fuelPercent=80;
  modules['@kit.NotificationKit'].notificationManager.cancel=async()=>{throw Error('permission revoked');};
  await restarted.update({},true);
  assert.equal(values.get(gauge),false);
  enabled=true;vehicle.fuelPercent=15;
  await restarted.update({},true);
  assert.equal(published.filter(n=>n.id===87).length,3);
  await restarted.setWaitingEnabled({},true);
  await restarted.update({},false);assert.match(published.at(-1).content.normal.title,/停车中/);
});

test('release check selects a newer packaged Harmony release from the project', () => {
  const {latestHap} = platform('AppUpdate', {'@kit.NetworkKit': {}});
  const base = 'https://github.com/sisi4376/BRZ-Garage/releases/download/v5/';
  const asset = (version, suffix = 'signed', prefix = base) => {
    const name = 'BRZ-Garage-Harmony-' + version + '-' + suffix + '.hap';
    return {name, size: 100, browser_download_url: prefix + name};
  };
  const releases = [
    {draft: true, assets: [asset('9.0.0')]},
    {draft: false, assets: [asset('0.6.9'), asset('0.10.0'), asset('0.12.0','unsigned'),
      asset('0.13.0','signed','https://example.org/'), {...asset('0.20.0'), size: 0}]}
  ];
  assert.equal(latestHap(releases, '0.6.8').url, releases[1].assets[1].browser_download_url);
  assert.equal(latestHap(releases, '0.10.0').url, '');
  assert.equal(latestHap([], '0.6.8').url, '');
});
