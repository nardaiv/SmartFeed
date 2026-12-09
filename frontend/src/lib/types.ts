// Shared message types: mirror docs/protocol.md §1. Keep in sync with the firmware (core/json_codec.cpp).

export type Mode = "setup" | "normal" | "eco" | "safe";
export type FeederState = "idle" | "prechime" | "opening" | "dispensing" | "closing" | "settle" | "fault";
export type Link = "off" | "connecting" | "up";
export type FeedSource = "schedule" | "button" | "web" | "ble" | "cloud";

export interface Info {
  proto: number;
  device_id: string;
  model: string;
  fw: string;
  www: string;
  mode: Mode;
  time_synced: boolean;
  cloud: { enabled: boolean; url: string };
  ota_repo: string;
  pin_set?: boolean;
}

export interface Status {
  ts: number;
  bowl_g: number;
  hopper_pct: number;
  hopper_mm: number;
  vbat_mv: number;               // 0 when no battery is configured
  /** Config power.battery. Missing on firmware older than this field. */
  battery?: boolean;
  /** While a feed runs: the portion asked for and the grams that reached the bowl so far. */
  feed_target_g?: number;
  feed_dispensed_g?: number;
  mode: Mode;
  time_synced: boolean;
  feeder: FeederState;
  next_feed?: { slot: number; ts: number; grams: number };
  wifi: Link;
  rssi: number;
  ble: Link;
  cloud: Link;
  ip: string;
  uptime_s: number;
}

export type EventType =
  | "feed_start" | "feed_done" | "feed_fault" | "feed_missed" | "feed_interrupted"
  | "low_food" | "battery_low" | "mode_changed" | "time_synced" | "reset"
  | "ota_started" | "ota_done" | "ota_failed" | "config_changed";

export interface FeederEvent {
  ts: number;
  type: EventType;
  source: FeedSource;
  data: Record<string, unknown>;
}

export interface ScheduleSlot { id: number; time: string; grams: number; enabled: boolean }

export interface Config {
  v: 1;
  name: string;
  tz: string;
  schedule: ScheduleSlot[];
  feed: { default_g: number; max_open_ms: number; grace_min: number; chime: boolean; overshoot_g: number };
  hopper: { empty_mm: number; full_mm: number; low_pct: number };
  scale: { factor: number; offset: number };
  power: { eco_sample_min: number; oled_timeout_s: number; ble_in_normal: boolean; battery?: boolean };
  ota: { repo: string; auto_check: boolean };
  cloud: { enabled: boolean; url: string };
}

export interface Command { id?: string; cmd: string; args?: Record<string, unknown> }
export interface Ack { id: string; ok: boolean; error?: string | null; [k: string]: unknown }

/** Decoded 16-byte raw log record (see lib/logs.ts). */
export interface LogRecord {
  ts: number;
  bowl_g: number;
  hopper_mm: number;
  vbat_mv: number;
  type: "sample" | "feed" | "event";
  unsynced: boolean;
  eco: boolean;
}

/** WebSocket frame envelope (protocol.md §3). */
export type Frame =
  | { t: "status"; d: Status }
  | { t: "event"; d: FeederEvent }
  | { t: "ack"; d: Ack }
  | { t: "ota"; d: { phase: string; pct?: number; error?: string; [k: string]: unknown } };
