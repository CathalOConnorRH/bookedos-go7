// SPDX-License-Identifier: AGPL-3.0-only
import { Device, usbSupported, type Reply } from './device.ts';
import { stage } from './transfer.ts';

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const show = (id: string, on = true) => { $(id).hidden = !on; };
const err = (m: string) => { $('err').textContent = m; };
const mib = (n: number) => `${(n / 1048576).toFixed(n > 104857600 ? 0 : 1)} MiB`;

let device: Device | null = null;
let offer: Reply | null = null;

if (!usbSupported()) { show('nousb'); ($('connect') as HTMLButtonElement).disabled = true; }

$('connect').addEventListener('click', async () => {
  err('');
  try {
    device = await Device.connect();
    if (!device) return;
    show('prep', false);
    // a device on its original system (or a BookedOS before 1.0.1) has no update identity: say so, never "up to date"
    const v = await device.version();
    if (!v || v.schema !== 2) {
      if (v) $('stockBody').textContent = `This device runs ${v.name ?? 'an early BookedOS'}, which this page cannot update. Install the current BookedOS with the installer: bookedos.dev/install.`;
      show('first', false); show('stock'); show('prep');
      return;
    }
    show('first', false);
    await check();
  } catch (e) {
    err(`${(e as Error).message}. Check that USB debugging is on and that you tapped Allow on the device.`);
  }
});

$('recheck').addEventListener('click', () => check().catch((e) => err((e as Error).message)));

async function check() {
  if (!device) return;
  err('');
  show('offer');
  $('offerTitle').textContent = 'Checking for updates';
  $('offerBody').textContent = 'The device is checking its update list.';
  show('install', false); show('notes', false);
  const v = await device.version();
  const r = await device.call('check');
  if (r.result === 'error') throw new Error(r.message || 'The device could not check');
  if (!r.result) throw new Error('The device’s System update app did not answer. Restart the device and connect again');
  if (r.result !== 'offer') {
    offer = null;
    $('offerTitle').textContent = 'Up to date';
    $('offerBody').textContent = v ? `This device runs ${v.name ?? 'BookedOS'}.` : 'This device has the latest update.';
    return;
  }
  offer = r;
  $('offerTitle').textContent = `${r.name || 'An update'} is ready`;
  $('offerBody').textContent = `${mib(Number(r.size))} to copy. ${v ? `This device runs ${v.name}.` : ''}`;
  if (r.notes_path) {
    try { const n = await fetch(r.notes_path, { cache: 'no-store' }); if (n.ok) { $('notes').textContent = await n.text(); show('notes'); } } catch {}
  } else if (r.notes) { $('notes').textContent = r.notes; show('notes'); }
  show('install');
}

$('install').addEventListener('click', async () => {
  if (!device || !offer) return;
  err('');
  ($('install') as HTMLButtonElement).disabled = true;
  show('prog');
  try {
    const s = await device.call('staging');
    if (s.result !== 'ok') throw new Error(s.message || 'The device did not give a place for the update');
    await stage(device, s, (done, total, note) => {
      ($('fill') as HTMLElement).style.width = `${(100 * done) / total}%`;
      $('progText').textContent = `${note}: ${mib(done)} of ${mib(total)}`;
    });
    $('progText').textContent = 'The device is checking and installing the update';
    const go = await device.call('install', s.staging_id);
    if (go.result !== 'ok') throw new Error(go.message || 'The device did not start the install');
    await watch(go.request);
  } catch (e) {
    err(`${(e as Error).message}. Connect again to resume. Parts already copied are kept.`);
  } finally {
    ($('install') as HTMLButtonElement).disabled = false;
  }
});

async function watch(request: string) {
  for (let i = 0; i < 900; i++) {
    await new Promise((r) => setTimeout(r, 2000));
    let st: Reply;
    try { st = await device!.call('status'); } catch { break; }
    if (st.handled !== request) continue;                 // the engine has not answered this install yet
    if (st.error) { finish('The update was not installed', st.error); return; }
    if (st.state === 'restart') {
      finish('Restart to finish', 'The update is verified and in place. The device starts the new version on its next restart. If the new version fails to start twice, the device puts the previous version back.');
      show('restartRow');
      return;
    }
    finish('Installed', `This device now runs ${st.installed_name || 'the new version'}.`);
    return;
  }
  finish('The device is finishing the update', 'It restarts on its own. You can unplug it once it shows the lock screen.');
}

function finish(title: string, body: string) {
  show('offer', false); show('done');
  $('doneTitle').textContent = title; $('doneBody').textContent = body;
}

$('restartNow').addEventListener('click', async () => {
  try { const r = await device!.call('restart'); if (r.result !== 'ok') throw new Error(r.message || 'The device did not restart'); $('doneBody').textContent = 'The device is restarting into the new version.'; show('restartRow', false); }
  catch (e) { err((e as Error).message); }
});
