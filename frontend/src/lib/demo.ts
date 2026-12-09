// DEV ONLY: a fake feeder with a week of data, so every page can be viewed without hardware
// (`npm run dev`, then open /?demo, or /?demo=setup for the setup wizard). main.tsx imports this
// only when import.meta.env.DEV, so it is not part of the device or cloud builds.
import type { Transport } from "./transport";
import type { Ack, Config, FeederEvent, Frame, Info, LogRecord, Status } from "./types";

const DAY = 86400;

export function demoTransport(setup = false): Transport {
  const now = Math.floor(Date.now() / 1000);
  const midnight = now - ((now + 7 * 3600) % DAY);   // UTC+7, like the analytics default

  const records: LogRecord[] = [];
  const events: FeederEvent[] = [];
  let bowl = 5;   // carried over midnight
  for (let d = 6; d >= 0; d--) {
    const day = midnight - d * DAY;
    const appetite = [1, 0.8, 1.1, 0.9, 1.2, 0.7, 1][d];
    for (let t = day; t < Math.min(day + DAY, now); t += 900) {
      const hour = (t - day) / 3600;
      if (hour === 7 || hour === 18) {
        bowl += 30;
        events.push({ ts: t, type: "feed_done", source: "schedule", data: { dispensed_g: 30.4 } });
      } else if ((hour > 7.4 && hour < 8.1) || (hour > 18.4 && hour < 19.1)) {
        bowl = Math.max(2, bowl - 9 * appetite);
      }
      records.push({ ts: t, bowl_g: bowl, hopper_mm: 90 + (6 - d) * 12, vbat_mv: 0, type: "sample", unsynced: false, eco: false });
    }
  }

  const info: Info = {
    proto: 1, device_id: "demo-0001", model: "esp32s3-n16r8", fw: "1.0.0", www: "1.0.0", mode: setup ? "setup" : "normal",
    time_synced: true, cloud: { enabled: false, url: "" }, ota_repo: "OWNER/REPO", pin_set: false,
  };
  let status: Status = {
    ts: now, bowl_g: 12, hopper_pct: 62, hopper_mm: 160, vbat_mv: 0, battery: false, feed_target_g: 0, feed_dispensed_g: 0, mode: info.mode, time_synced: true, feeder: "idle",
    next_feed: { slot: 2, ts: midnight + DAY + 7 * 3600, grams: 30 }, wifi: "up", rssi: -54, ble: "off",
    cloud: "off", ip: "192.168.1.50", uptime_s: 90000,
  };
  let config: Config = {
    v: 1, name: "Mochi's feeder", tz: "WIB-7",
    schedule: [{ id: 1, time: "07:00", grams: 30, enabled: true }, { id: 2, time: "18:00", grams: 30, enabled: true }],
    feed: { default_g: 20, max_open_ms: 8000, grace_min: 30, chime: true, overshoot_g: 2 },
    hopper: { empty_mm: 250, full_mm: 40, low_pct: 15 }, scale: { factor: 420, offset: 0 },
    power: { eco_sample_min: 15, oled_timeout_s: 60, ble_in_normal: true, battery: false },
    ota: { repo: "OWNER/REPO", auto_check: true }, cloud: { enabled: false, url: "" },
  };

  // Live behaviour: a status frame every second (like the feeder's WebSocket) and a feed that takes a few
  // seconds to pour, so the sensor card and the progress bar can be seen working.
  const listeners = new Set<(f: Frame) => void>();
  let timer: ReturnType<typeof setInterval> | null = null;
  const push = () => {
    status = { ...status, ts: Math.floor(Date.now() / 1000), uptime_s: status.uptime_s + 1 };
    listeners.forEach((h) => h({ t: "status", d: status }));
  };
  const applyBattery = () => {
    const on = !!config.power.battery;
    status = { ...status, battery: on, vbat_mv: on ? 3980 : 0 };
  };
  const pour = (grams: number) => {
    let got = 0;
    status = { ...status, feeder: "dispensing", feed_target_g: grams, feed_dispensed_g: 0 };
    const t = setInterval(() => {
      const before = got;
      got = Math.min(grams, got + 1.5 + Math.random());
      status = { ...status, bowl_g: status.bowl_g + (got - before), feed_dispensed_g: got, hopper_mm: status.hopper_mm + 0.3 };
      if (got >= grams) {
        clearInterval(t);
        status = { ...status, feeder: "idle", feed_target_g: 0, feed_dispensed_g: 0 };
      }
      push();
    }, 500);
  };

  return {
    kind: "local",
    info: async () => info,
    status: async () => status,
    getConfig: async () => config,
    putConfig: async (c) => {
      config = { ...config, ...c, power: { ...config.power, ...c.power } };
      applyBattery();
      return config;
    },
    command: async (c): Promise<Ack> => {
      if (c.cmd === "feed" && status.feeder === "idle") pour(Number(c.args?.grams ?? 20));
      if (c.cmd === "tare") { status = { ...status, bowl_g: 0 }; push(); }
      return { id: c.id ?? "demo", ok: true };
    },
    logs: async (from, to) => records.filter((r) => r.ts >= from && r.ts < to),
    logDays: async () => [],
    events: async () => events,
    subscribe: (h) => {
      listeners.add(h);
      timer ??= setInterval(push, 1000);
      return () => {
        listeners.delete(h);
        if (listeners.size === 0 && timer) { clearInterval(timer); timer = null; }
      };
    },
  };
}
