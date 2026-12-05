import { afterEach, describe, expect, it, vi } from "vitest";
import { fetchPublicConfig, googleLogin } from "./cloudAuth";

const reply = (status: number, body: unknown) =>
  vi.fn().mockResolvedValue({ ok: status < 300, status, json: async () => body });

afterEach(() => vi.unstubAllGlobals());

describe("cloud auth helpers", () => {
  it("reads the Google client id from the server", async () => {
    vi.stubGlobal("fetch", reply(200, { googleClientId: "abc", signupEnabled: false }));
    expect(await fetchPublicConfig()).toEqual({ googleClientId: "abc", signupEnabled: false });
  });

  it("falls back to email/password only when the server has no config endpoint", async () => {
    vi.stubGlobal("fetch", reply(404, {}));
    expect((await fetchPublicConfig()).googleClientId).toBe("");
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("offline")));
    expect((await fetchPublicConfig()).googleClientId).toBe("");
  });

  it("posts the ID token and reports success or the server's message", async () => {
    const ok = reply(200, { ok: true });
    vi.stubGlobal("fetch", ok);
    expect(await googleLogin("tok")).toBeNull();
    const [url, init] = ok.mock.calls[0];
    expect(url).toBe("/api/v1/auth/google");
    expect(JSON.parse(init.body)).toEqual({ id_token: "tok" });
    expect(init.credentials).toBe("include");

    vi.stubGlobal("fetch", reply(403, { error: "sign-ups are closed on this server" }));
    expect(await googleLogin("tok")).toBe("sign-ups are closed on this server");
  });
});
