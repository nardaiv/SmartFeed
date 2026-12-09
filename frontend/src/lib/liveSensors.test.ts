import { describe, expect, it } from "vitest";
import { batteryText, freshness } from "../components/LiveSensors";
import type { Status } from "./types";

const base = { vbat_mv: 0 } as Status;

describe("batteryText", () => {
  it("says there is no battery instead of showing a number", () => {
    expect(batteryText({ ...base, battery: false, vbat_mv: 4100 })).toEqual({ text: "No battery (powered by USB)", warn: false });
  });
  it("shows volts, and warns when low", () => {
    expect(batteryText({ ...base, battery: true, vbat_mv: 3980 })).toEqual({ text: "3.98 V", warn: false });
    expect(batteryText({ ...base, battery: true, vbat_mv: 3300 }).warn).toBe(true);
  });
  it("does not invent a value when enabled but unread", () => {
    expect(batteryText({ ...base, battery: true }).text).toBe("Waiting for a reading");
  });
  it("copes with firmware that predates the setting", () => {
    expect(batteryText({ ...base, vbat_mv: 3900 }).text).toBe("3.90 V");
    expect(batteryText(base).text).toBe("Not reported by this firmware");
  });
});

describe("freshness", () => {
  it("is live while updates keep coming", () => expect(freshness(2)).toEqual({ label: "Live", state: "live" }));
  it("then reports the age", () => {
    expect(freshness(12)).toEqual({ label: "Updated 12 s ago", state: "slow" });
    expect(freshness(45).state).toBe("stale");
    expect(freshness(300).label).toBe("Updated 5 min ago");
  });
});
