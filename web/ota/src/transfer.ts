// SPDX-License-Identifier: AGPL-3.0-only
// Copies an update into the device's staging folder in 16 MiB chunks, resumable: complete chunks stay, an interrupted
// chunk (still named .part) is sent again whole, and only missing byte ranges are fetched from the update server.

import type { Reply } from './device.ts';
import { Device, quote } from './device.ts';

export type Progress = (done: number, total: number, note: string) => void;

export function chunkPlan(size: number, chunk: number): { name: string; start: number; end: number }[] {
  const out = [];
  for (let i = 0, start = 0; start < size; i++, start += chunk) {
    out.push({ name: `chunk-${String(i).padStart(4, '0')}`, start, end: Math.min(size, start + chunk) - 1 });
  }
  return out;
}

export async function stage(t: Device, s: Reply, progress: Progress, origin = location.origin): Promise<void> {
  const dir = quote(s.staging_dir);
  const size = Number(s.size), chunk = Number(s.chunk_size);
  if (!(size > 0) || !(chunk > 0)) throw new Error('The device did not describe the update');
  await t.shell(`mkdir -p ${dir}`);
  const have = await t.listDir(dir);
  const plan = chunkPlan(size, chunk);
  let done = plan.filter((c) => have.get(c.name) === c.end - c.start + 1).reduce((n, c) => n + (c.end - c.start + 1), 0);
  progress(done, size, done ? 'Carrying on where the last copy stopped' : 'Copying the update to the device');

  // the update list and key list the device checked, as files beside the chunks
  for (const [file, path] of [[s.keys_file, s.keys_path], [s.feed_file, s.feed_path]] as const) {
    const r = await fetch(new URL(path, origin), { cache: 'no-store' });
    if (!r.ok || !r.body) throw new Error(`Could not fetch ${path} (${r.status})`);
    await t.push(`${dir}/${quote(file)}`, r.body);
  }

  for (const c of plan) {
    if (have.get(c.name) === c.end - c.start + 1) continue;
    const r = await fetch(new URL(s.payload_path, origin), { headers: { Range: `bytes=${c.start}-${c.end}` } });
    if (r.status !== 206 || !r.body) throw new Error(`The update server did not send part ${c.name} (${r.status})`);
    let sent = 0;
    const counted = r.body.pipeThrough(new TransformStream<Uint8Array, Uint8Array>({
      transform(b, ctl) { sent += b.byteLength; progress(done + sent, size, 'Copying the update to the device'); ctl.enqueue(b); },
    }));
    await t.push(`${dir}/${c.name}.part`, counted);
    if (sent !== c.end - c.start + 1) throw new Error('A part arrived short; connect again to carry on');
    await t.shell(`mv ${dir}/${c.name}.part ${dir}/${c.name}`);
    done += sent;
  }
  progress(size, size, 'Copied');
}
