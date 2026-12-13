import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { liveSocket } from "./transport";

class FakeSocket {
  static all: FakeSocket[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((m: { data: string }) => void) | null = null;
  onclose: (() => void) | null = null;
  closed = false;
  constructor(public url: string) { FakeSocket.all.push(this); }
  close() { this.closed = true; }
  send() {}
}

beforeEach(() => { FakeSocket.all = []; vi.useFakeTimers(); vi.stubGlobal("WebSocket", FakeSocket); });
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

const beat = () => FakeSocket.all.at(-1)!.onmessage!({ data: '{"t":"status","d":{}}' });

describe("liveSocket", () => {
  it("replaces a socket that goes silent without closing", () => {
    const stop = liveSocket("ws://x", () => {}, undefined, { staleMs: 8000 });
    for (let i = 0; i < 20; i++) { vi.advanceTimersByTime(1000); beat(); }
    expect(FakeSocket.all).toHaveLength(1);
    vi.advanceTimersByTime(10000);
    expect(FakeSocket.all).toHaveLength(2);
    expect(FakeSocket.all[0].closed).toBe(true);
    stop();
  });

  it("caps the retry delay", () => {
    const stop = liveSocket("ws://x", () => {}, undefined, { maxDelayMs: 5000 });
    for (let i = 0; i < 6; i++) {
      const n = FakeSocket.all.length;
      FakeSocket.all.at(-1)!.onclose!();
      vi.advanceTimersByTime(5000);
      expect(FakeSocket.all).toHaveLength(n + 1);
    }
    stop();
  });

  it("stops for good when unsubscribed", () => {
    const stop = liveSocket("ws://x", () => {}, undefined, { staleMs: 8000 });
    FakeSocket.all[0].onclose!();
    stop();
    vi.advanceTimersByTime(60000);
    expect(FakeSocket.all).toHaveLength(1);
  });
});
