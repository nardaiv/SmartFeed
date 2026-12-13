// Transport abstraction (docs/architecture.md §3): the UI talks to a Transport, never to fetch() directly.
//   LocalTransport: the device build, same-origin HTTP + /ws on the ESP32 (smartfeed.local or 192.168.4.1)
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

// ---- local PIN session (docs/protocol.md §2: optional PIN → Bearer token) ----
const TOKEN_KEY = "pf.token";
export const AUTH_REQUIRED_EVENT = "pf-auth-required";
export const getToken = () => localStorage.getItem(TOKEN_KEY) ?? "";
export const setToken = (t: string) => (t ? localStorage.setItem(TOKEN_KEY, t) : localStorage.removeItem(TOKEN_KEY));

/** fetch() against the feeder with the session token attached. */
export function localFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const headers = new Headers(init.headers);
  const t = getToken();
  if (t) headers.set("Authorization", `Bearer ${t}`);
  return fetch(url, { ...init, headers });
}

async function json<T>(res: Response): Promise<T> {
  if (res.status === 401) window.dispatchEvent(new Event(AUTH_REQUIRED_EVENT));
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

export interface SocketOptions {
  staleMs?: number;      // replace a socket that has been silent this long (only for a sender with a steady beat)
  maxDelayMs?: number;   // longest wait between reconnect attempts
}

/** Reconnecting WebSocket with exponential backoff. */
export function liveSocket(url: string, onFrame: FrameHandler, onOpen?: (ws: WebSocket) => void,
                           { staleMs, maxDelayMs = 30000 }: SocketOptions = {}): () => void {
  let ws: WebSocket | null = null;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let delay = 1000;
  let heard = Date.now();   // last sign of life: a connection attempt or a message
  const connect = () => {
    retry = undefined;
    heard = Date.now();
    ws = new WebSocket(url);
    ws.onopen = () => { delay = 1000; onOpen?.(ws!); };
    ws.onmessage = (m) => { heard = Date.now(); try { onFrame(JSON.parse(m.data)); } catch { /* ignore */ } };
    ws.onclose = () => {
      retry = setTimeout(connect, delay);
      delay = Math.min(delay * 2, maxDelayMs);
    };
  };
  const drop = () => {
    clearTimeout(retry);
    if (!ws) return;
    ws.onopen = ws.onmessage = ws.onclose = null;   // a dead socket may report "closed" much later, or never
    ws.close();
  };
  const restart = () => { drop(); connect(); };
  // A link can die without the browser noticing: no close event, just silence.
  const watchdog = staleMs
    ? setInterval(() => { if (retry === undefined && Date.now() - heard > staleMs) restart(); }, 1000)
    : undefined;
  // Coming back to the tab: don't sit out the retry delay (browsers also slow timers in hidden tabs).
  const onVisible = () => {
    if (document.visibilityState !== "visible") return;
    if (retry !== undefined || (staleMs && Date.now() - heard > 3000)) restart();
  };
  if (typeof document !== "undefined") document.addEventListener("visibilitychange", onVisible);
  connect();
  return () => {
    clearInterval(watchdog);
    if (typeof document !== "undefined") document.removeEventListener("visibilitychange", onVisible);
    drop();
  };
}

export class LocalTransport implements Transport {
  readonly kind = "local" as const;
  constructor(private base = "") {}

  info() { return localFetch(`${this.base}/api/info`).then(json<Info>); }
  status() { return localFetch(`${this.base}/api/status`).then(json<Status>); }
  getConfig() { return localFetch(`${this.base}/api/config`).then(json<Config>); }
  putConfig(c: Partial<Config>) {
    return localFetch(`${this.base}/api/config`, {
      method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify(c),
    }).then(json<Config>);
  }
  command(c: Command) {
    return localFetch(`${this.base}/api/command`, {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(c),
    }).then(json<Ack>);
  }
  async logDays() { return (await localFetch(`${this.base}/api/logs`).then(json<{ days: string[] }>)).days; }
  async logs(from: number, to: number) {
    // Binary is ~4x smaller than NDJSON; the device streams it in chunks.
    const res = await localFetch(`${this.base}/api/logs?from=${from}&to=${to}`);
    if (!res.ok) throw new Error(`logs ${res.status}`);
    return decodeRecords(await res.arrayBuffer());
  }
  async events() { return parseNdjson<FeederEvent>(await (await localFetch(`${this.base}/api/events`)).text()); }
  subscribe(h: FrameHandler) {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    const host = this.base ? new URL(this.base).host : location.host;
    // With a PIN set, commands over the socket need {"t":"auth"} first; status works regardless.
    return liveSocket(`${proto}://${host}/ws`, h, (ws) => {
      const t = getToken();
      if (t) ws.send(JSON.stringify({ t: "auth", d: { token: t } }));
    }, { staleMs: 8000, maxDelayMs: 5000 });   // the feeder sends status every second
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
