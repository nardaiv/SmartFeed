// Cloud-only pages (built with --mode cloud): account + device list + pairing code.
import { useEffect, useRef, useState } from "react";
import { fetchPublicConfig, googleLogin, loadGoogle } from "../lib/cloudAuth";
import { Logo } from "../components/Logo";

function GoogleButton({ clientId, onLogin, onError }: { clientId: string; onLogin: () => void; onError: (m: string) => void }) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    let live = true;
    loadGoogle().then((gsi) => {
      if (!live || !box.current) return;
      gsi.initialize({
        client_id: clientId,
        callback: async ({ credential }) => {
          const err = await googleLogin(credential);
          if (err) onError(err); else onLogin();
        },
      });
      gsi.renderButton(box.current, { type: "standard", theme: "outline", size: "large", text: "continue_with", shape: "pill", width: 280 });
    }).catch((e: Error) => live && onError(e.message));
    return () => { live = false; };
  }, [clientId]); // eslint-disable-line react-hooks/exhaustive-deps
  return <div ref={box} style={{ display: "flex", justifyContent: "center", minHeight: 44 }} />;
}

export function CloudLogin({ onLogin }: { onLogin: () => void }) {
  const [googleId, setGoogleId] = useState("");
  useEffect(() => { fetchPublicConfig().then((c) => setGoogleId(c.googleClientId)); }, []);
  const [mode, setMode] = useState<"login" | "signup">("login");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [err, setErr] = useState<string | null>(null);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setErr(null);
    const res = await fetch(`/api/v1/auth/${mode}`, {
      method: "POST", credentials: "include",
      headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password }),
    });
    if (res.ok) onLogin();
    else setErr((await res.json().catch(() => ({}))).error ?? `HTTP ${res.status}`);
  };

  return (
    <div className="app setup">
      <h1 className="brand"><Logo />SmartFeed Cloud</h1>
      <p className="muted">An account is only needed for remote access. The feeder works fully without one.</p>
      {googleId && (
        <section className="card">
          <GoogleButton clientId={googleId} onLogin={onLogin} onError={setErr} />
          <p className="muted small" style={{ textAlign: "center", margin: "8px 0 0" }}>or use email and password</p>
        </section>
      )}
      <form className="card" onSubmit={submit}>
        <label>Email <input type="email" required value={email} onChange={(e) => setEmail(e.target.value)} /></label>
        <label>Password <input type="password" required minLength={8} value={password} onChange={(e) => setPassword(e.target.value)} /></label>
        <button className="primary" type="submit">{mode === "login" ? "Log in" : "Create account"}</button>
        {err && <p className="banner low">{err}</p>}
      </form>
      <button className="link" onClick={() => setMode(mode === "login" ? "signup" : "login")}>
        {mode === "login" ? "No account? Sign up" : "Have an account? Log in"}
      </button>
    </div>
  );
}

interface Device { id: string; name: string; online: boolean; last_seen: number; fw: string }

export function DevicePicker({ onPick }: { onPick: (id: string) => void }) {
  const [devices, setDevices] = useState<Device[] | null>(null);
  const [claim, setClaim] = useState<{ code: string; expires_at: number } | null>(null);

  const load = () => fetch("/api/v1/devices", { credentials: "include" }).then((r) => r.json()).then(setDevices);
  useEffect(() => { load(); }, []);

  const newCode = async () => {
    const res = await fetch("/api/v1/claims", { method: "POST", credentials: "include" });
    setClaim(await res.json());
  };

  return (
    <div className="app setup">
      <h1>Your feeders</h1>
      <section className="card">
        {devices === null && <p>Loading…</p>}
        {devices?.length === 0 && <p className="muted">No feeders paired yet.</p>}
        <ul className="events">
          {devices?.map((d) => (
            <li key={d.id}>
              <button className="link" onClick={() => onPick(d.id)}>{d.name || d.id}</button>{" "}
              <span className={`pill ${d.online ? "ok" : "bad"}`}>{d.online ? "online" : "offline"}</span>
            </li>
          ))}
        </ul>
      </section>
      <section className="card">
        <h2>Add a feeder</h2>
        <button onClick={newCode}>Get pairing code</button>
        {claim && (
          <p>Code: <strong className="code">{claim.code}</strong>, valid until {new Date(claim.expires_at * 1000).toLocaleTimeString()}.
            Enter it in the feeder's local page (Settings → Remote access) or in the app, then <button className="link" onClick={load}>refresh</button>.</p>
        )}
      </section>
    </div>
  );
}
