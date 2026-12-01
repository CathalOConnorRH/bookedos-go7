// SPDX-License-Identifier: AGPL-3.0-only
// Talking to the device over adb (WebUSB). The page carries bytes and decides nothing: the device's System updates app
// picks the update, and its root engine checks the signature and every hash again before installing.

import { Adb, AdbDaemonTransport } from '@yume-chan/adb';
import { AdbDaemonWebUsbDeviceManager } from '@yume-chan/adb-daemon-webusb';
import AdbWebCredentialStore from '@yume-chan/adb-credential-web';

export type Reply = Record<string, string>;

const PROVIDER = 'content://com.bookedos.updater.usb';

export function usbSupported(): boolean {
  return typeof navigator !== 'undefined' && 'usb' in navigator && !!AdbDaemonWebUsbDeviceManager.BROWSER;
}

export class Device {
  readonly adb: Adb;
  readonly name: string;
  private constructor(adb: Adb, name: string) { this.adb = adb; this.name = name; }

  static async connect(): Promise<Device | null> {
    const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
    if (!manager) throw new Error('This browser cannot reach USB devices. Use Chrome or Edge on a computer.');
    const device = await manager.requestDevice();
    if (!device) return null;
    const connection = await device.connect();
    const transport = await AdbDaemonTransport.authenticate({
      serial: device.serial,
      connection,
      credentialStore: new AdbWebCredentialStore('BookedOS updater'),
    });
    return new Device(new Adb(transport), device.name || 'device');
  }

  async shell(cmd: string): Promise<string> {
    return this.adb.subprocess.noneProtocol.spawnWaitText(cmd);
  }

  async call(method: string, arg?: string): Promise<Reply> {
    const a = arg ? ` --arg ${quote(arg)}` : '';
    const out = await this.shell(`content call --uri ${PROVIDER} --method ${method}${a}`);
    return parseReply(out);
  }

  async version(): Promise<Record<string, unknown> | null> {
    try { return JSON.parse(await this.shell('cat /system/etc/bookedos/version.json')); } catch { return null; }
  }

  /** Names and sizes of the files already in a staging folder. */
  async listDir(dir: string): Promise<Map<string, number>> {
    const out = await this.shell(`ls -ln ${quote(dir)} 2>/dev/null`);
    const files = new Map<string, number>();
    for (const line of out.split('\n')) {
      const m = line.trim().split(/\s+/);
      if (m.length >= 8 && m[0].startsWith('-')) files.set(m[m.length - 1], Number(m[4]));
    }
    return files;
  }

  async push(path: string, body: ReadableStream<Uint8Array>): Promise<void> {
    const sync = await this.adb.sync();
    try { await sync.write({ filename: path, file: body as never }); } finally { await sync.dispose(); }
  }

  async close() { await this.adb.close(); }
}

/** `content call` prints `Result: Bundle[{key=value, ...}]`. The provider also sends the whole reply as base64 JSON
 *  in `b64`, which is safe to cut out; plain fields are a fallback for older updater builds. */
export function parseReply(out: string): Reply {
  const b64 = out.match(/\bb64=([A-Za-z0-9+/=]+)/);
  if (b64) {
    const json = new TextDecoder().decode(Uint8Array.from(atob(b64[1]), (c) => c.charCodeAt(0)));
    const o = JSON.parse(json) as Record<string, unknown>;
    return Object.fromEntries(Object.entries(o).map(([k, v]) => [k, v == null ? '' : String(v)]));
  }
  const body = out.match(/Bundle\[\{(.*)\}\]/s)?.[1] ?? '';
  const r: Reply = {};
  for (const m of body.matchAll(/(?:^|, )([a-z_]+)=([^,]*)/g)) r[m[1]] = m[2];
  return r;
}

export function quote(s: string): string {
  if (!/^[A-Za-z0-9._\/:-]+$/.test(s)) throw new Error('Unexpected characters in a path from the device');
  return s;
}
