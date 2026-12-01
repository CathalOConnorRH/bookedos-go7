// SPDX-License-Identifier: AGPL-3.0-only
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chunkPlan } from '../src/transfer.ts';
import { parseReply, quote } from '../src/device.ts';

test('chunk plan covers every byte once', () => {
  const p = chunkPlan(40 * 1048576 + 5, 16 * 1048576);
  assert.equal(p.length, 3);
  assert.deepEqual(p.map((c) => c.name), ['chunk-0000', 'chunk-0001', 'chunk-0002']);
  assert.equal(p[2].end, 40 * 1048576 + 4);
  assert.equal(p.reduce((n, c) => n + c.end - c.start + 1, 0), 40 * 1048576 + 5);
});

test('reply parsed from base64 JSON, notes with commas survive', () => {
  const json = JSON.stringify({ result: 'offer', name: 'BookedOS 1.0.2', notes: 'a, b=c, d' , size: 5 });
  const out = `Result: Bundle[{b64=${btoa(json)}, result=offer, notes=a, b=c, d}]`;
  const r = parseReply(out);
  assert.equal(r.notes, 'a, b=c, d'); assert.equal(r.size, '5');
});

test('plain bundle fallback', () => {
  assert.equal(parseReply('Result: Bundle[{result=ok, staging_id=2026112001-5f530ac67be1}]').staging_id, '2026112001-5f530ac67be1');
});

test('paths from the device are restricted', () => {
  assert.equal(quote('/data/local/tmp/bookedos-staging/2026112001-5f530ac67be1'), '/data/local/tmp/bookedos-staging/2026112001-5f530ac67be1');
  assert.throws(() => quote('/x; rm -rf /'));
});
