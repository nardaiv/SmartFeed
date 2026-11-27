import { describe, expect, it } from "vitest";
import fixture from "./__fixtures__/one-day.json";
import { appetiteAlert, dailySummaries, daysUntilEmpty, detectMeals } from "./analytics";
import { decodeRecords, encodeRecord } from "./logs";
import { compareSemver } from "./github";
import type { FeederEvent, LogRecord } from "./types";

const records = fixture.records as LogRecord[];
const events = fixture.events as FeederEvent[];

describe("analytics (shared fixture: the Android app must match these)", () => {
  it("detects meals", () => {
    expect(detectMeals(records)).toEqual(fixture.expected.meals);
  });

  it("summarises days in local time", () => {
    expect(dailySummaries(records, events, fixture.tzOffsetMin)).toEqual(fixture.expected.days);
  });

  it("estimates days until the hopper is empty", () => {
    const d = daysUntilEmpty(records, fixture.emptyMm);
    expect(d).not.toBeNull();
    expect(d!).toBeGreaterThan(0);
  });

  it("flags appetite drops against the weekly median", () => {
    const week = [40, 41, 39, 40, 42, 40, 41].map((g, i) => ({ day: `d${i}`, dispensedG: 60, eatenG: g, meals: 2, leftoverG: 0 }));
    expect(appetiteAlert([...week, { day: "today", dispensedG: 60, eatenG: 20, meals: 1, leftoverG: 40 }])).toBe("low");
    expect(appetiteAlert([...week, { day: "today", dispensedG: 60, eatenG: 40, meals: 2, leftoverG: 20 }])).toBeNull();
  });
});

describe("raw log codec (matches firmware LogRecord + CRC16)", () => {
  it("round-trips and skips corrupted records", () => {
    const a = encodeRecord(records[1]);
    const b = encodeRecord(records[2]);
    b[3] ^= 0xff;  // corrupt the second record (torn write)
    const buf = new Uint8Array(32);
    buf.set(a, 0);
    buf.set(b, 16);
    const out = decodeRecords(buf.buffer);
    expect(out).toHaveLength(1);
    expect(out[0]).toEqual(records[1]);
  });
});

describe("semver", () => {
  it("compares versions with or without a v prefix", () => {
    expect(compareSemver("v1.2.0", "1.10.0")).toBeLessThan(0);
    expect(compareSemver("1.2.3", "1.2.3")).toBe(0);
    expect(compareSemver("2.0.0", "v1.9.9")).toBeGreaterThan(0);
  });
});
