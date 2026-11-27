// Decoder for the firmware's 16-byte raw log records (plan.md §6.4, hardware/src/core/app_state.h).
//   uint32 ts | int32 bowl_mg | uint16 hopper_mm | uint16 vbat_mv | uint8 type | uint8 flags | uint16 crc16
import type { LogRecord } from "./types";

export const RECORD_SIZE = 16;
const TYPES = ["sample", "feed", "event"] as const;

/** CRC-16/CCITT-FALSE: same as storage::crc16 in the firmware. */
export function crc16(bytes: Uint8Array): number {
  let crc = 0xffff;
  for (const b of bytes) {
    crc ^= b << 8;
    for (let i = 0; i < 8; i++) crc = crc & 0x8000 ? ((crc << 1) ^ 0x1021) & 0xffff : (crc << 1) & 0xffff;
  }
  return crc;
}

export function decodeRecords(buf: ArrayBuffer): LogRecord[] {
  const view = new DataView(buf);
  const bytes = new Uint8Array(buf);
  const out: LogRecord[] = [];
  for (let off = 0; off + RECORD_SIZE <= buf.byteLength; off += RECORD_SIZE) {
    const crc = view.getUint16(off + 14, true);
    if (crc16(bytes.subarray(off, off + 14)) !== crc) continue;  // torn write after power loss: skip
    const flags = view.getUint8(off + 13);
    out.push({
      ts: view.getUint32(off, true),
      bowl_g: view.getInt32(off + 4, true) / 1000,
      hopper_mm: view.getUint16(off + 8, true),
      vbat_mv: view.getUint16(off + 10, true),
      type: TYPES[view.getUint8(off + 12)] ?? "sample",
      unsynced: (flags & 1) !== 0,
      eco: (flags & 2) !== 0,
    });
  }
  return out;
}

/** Encoder: used by tests and by the dev mock. */
export function encodeRecord(r: LogRecord): Uint8Array {
  const buf = new ArrayBuffer(RECORD_SIZE);
  const v = new DataView(buf);
  v.setUint32(0, r.ts, true);
  v.setInt32(4, Math.round(r.bowl_g * 1000), true);
  v.setUint16(8, r.hopper_mm, true);
  v.setUint16(10, r.vbat_mv, true);
  v.setUint8(12, TYPES.indexOf(r.type));
  v.setUint8(13, (r.unsynced ? 1 : 0) | (r.eco ? 2 : 0));
  v.setUint16(14, crc16(new Uint8Array(buf, 0, 14)), true);
  return new Uint8Array(buf);
}

/** UTC day key used by the firmware's daily log files. */
export function dayKey(tsSec: number): string {
  return new Date(tsSec * 1000).toISOString().slice(0, 10).replace(/-/g, "");
}
