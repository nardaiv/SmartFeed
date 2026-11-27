// Transport abstraction (docs/architecture.md §3): the UI talks to a Transport, never to fetch() directly.
//   LocalTransport: the device build, same-origin HTTP + /ws on the ESP32 (petfeeder.local or 192.168.4.1)
//   CloudTransport: the cloud build, the Go server's /api/v1 for one selected device
import type { Ack, Command, Config, FeederEvent, Frame, Info, LogRecord, Status } from "./types";
import { decodeRecords } from "./logs";

export type FrameHandler = (f: Frame) => void;

export interface Transport {
  readonly kind: "local" | "cloud";
  info(): Promise<Info>;
  status(): Promise<Status>;
  getConfig(): Promise<Config>;
  putConfig(c: Partial<Config>): Promise<Config>;
  command(c: Command): Promise<Ack>;
  logs(from: number, to: number): Promise<LogRecord[]>;   // epoch seconds, from <= ts < to
  logDays(): Promise<string[]>;
  events(): Promise<FeederEvent[]>;
  subscribe(h: FrameHandler): () => void;    // live status/events; returns unsubscribe
}

async function json<T>(res: Response): Promise<T> {
  if (!res.ok) {
    let msg = `${res.status}`;
    try { msg = (await res.json()).error ?? msg; } catch { /* not JSON */ }
    throw new Error(msg);
  }
  return res.json() as Promise<T>;
}

function parseNdjson<T>(text: string): T[] {
  return text.split("\n").filter(Boolean).map((l) => JSON.parse(l) as T);
}

/** Reconnecting WebSocket with exponential backoff. */
function liveSocket(url: string, onFrame: FrameHandler): () => void {
  let ws: WebSocket | null = null;
  let closed = false;
  let delay = 1000;
  const connect = () => {
    ws = new WebSocket(url);
    ws.onopen = () => { delay = 1000; };
    ws.onmessage = (m) => { try { onFrame(JSON.parse(m.data)); } catch { /* ignore */ } };
    ws.onclose = () => {
      if (closed) return;
      setTimeout(connect, delay);
      delay = Math.min(delay * 2, 30000);
    };
  };
  connect();
  return () => { closed = true; ws?.close(); };
}

export class LocalTransport implements Transport {
  readonly kind = "local" as const;
  constructor(private base = "") {}

  info() { return fetch(`${this.base}/api/info`).then(json<Info>); }
  status() { return fetch(`${this.base}/api/status`).then(json<Status>); }
  getConfig() { return fetch(`${this.base}/api/config`).then(json<Config>); }
  putConfig(c: Partial<Config>) {
    return fetch(`${this.base}/api/config`, {
      method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify(c),
    }).then(json<Config>);
  }
  command(c: Command) {
    // Every command goes over the generic WS-compatible path: map the common ones to REST.
    const rest: Record<string, string> = { feed: "/api/feed", set_mode: "/api/mode", ota_start: "/api/ota/start" };
    const path = rest[c.cmd];
    if (path) {
      return fetch(`${this.base}${path}`, {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(c.args ?? {}),
      }).then(json<Ack>);
    }
    if (c.cmd === "set_time") {
      return fetch(`${this.base}/api/time`, {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(c.args),
      }).then(json<Ack>);
    }
    return fetch(`${this.base}/api/${c.cmd}`, { method: "POST" }).then(json<Ack>);
  }
  async logDays() { return (await fetch(`${this.base}/api/logs`).then(json<{ days: string[] }>)).days; }
  async logs(from: number, to: number) {
    // Binary is ~4x smaller than NDJSON; the device streams it in chunks.
    const res = await fetch(`${this.base}/api/logs?from=${from}&to=${to}`);
    if (!res.ok) throw new Error(`logs ${res.status}`);
    return decodeRecords(await res.arrayBuffer());
  }
  async events() { return parseNdjson<FeederEvent>(await (await fetch(`${this.base}/api/events`)).text()); }
  subscribe(h: FrameHandler) {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    const host = this.base ? new URL(this.base).host : location.host;
    return liveSocket(`${proto}://${host}/ws`, h);
  }
}

export class CloudTransport implements Transport {
  readonly kind = "cloud" as const;
  constructor(private deviceId: string) {}
  private dev(p: string) { return `/api/v1/devices/${encodeURIComponent(this.deviceId)}${p}`; }

  info() { return fetch(this.dev("/info"), { credentials: "include" }).then(json<Info>); }
  status() { return fetch(this.dev("/status"), { credentials: "include" }).then(json<Status>); }
  getConfig() { return fetch(this.dev("/config"), { credentials: "include" }).then(json<Config>); }
  putConfig(c: Partial<Config>) {
    return this.command({ cmd: "set_config", args: c as Record<string, unknown> }).then(() => this.getConfig());
  }
  command(c: Command) {
    return fetch(this.dev("/commands"), {
      method: "POST", credentials: "include",
      headers: { "Content-Type": "application/json" }, body: JSON.stringify(c),
    }).then(json<Ack>);
  }
  async logDays() { return []; }
  logs(from: number, to: number) {
    return fetch(this.dev(`/telemetry?from=${from}&to=${to}`), { credentials: "include" }).then(json<LogRecord[]>);
  }
  events() { return fetch(this.dev("/events"), { credentials: "include" }).then(json<FeederEvent[]>); }
  subscribe(h: FrameHandler) {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    return liveSocket(`${proto}://${location.host}/api/v1/ws?device=${encodeURIComponent(this.deviceId)}`, h);
  }
}
