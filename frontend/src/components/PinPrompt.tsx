// Shown when the feeder has an admin PIN and the request needed a session (HTTP 401).
import { useState } from "react";
import { setToken } from "../lib/transport";

export function PinPrompt({ onDone, onCancel }: { onDone: () => void; onCancel: () => void }) {
  const [pin, setPin] = useState("");
  const [err, setErr] = useState<string | null>(null);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    const res = await fetch("/api/auth", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ pin }),
    }).catch(() => null);
    if (res?.ok) {
      setToken((await res.json()).token);
      onDone();
      return;
    }
    if (res?.status === 429) setErr(`Too many attempts. Wait ${res.headers.get("Retry-After") ?? 60} s.`);
    else setErr("Wrong PIN");
    setPin("");
  };

  return (
    <div className="modal">
      <form className="card" onSubmit={submit}>
        <h2>Feeder PIN</h2>
        <p className="muted small">This feeder is protected with a PIN. Forgot it? Hold the feeder's button for 10 s (setup mode clears it).</p>
        <input autoFocus type="password" inputMode="numeric" pattern="[0-9]*" maxLength={8} value={pin} onChange={(e) => setPin(e.target.value)} />
        <div className="row">
          <button type="button" onClick={onCancel}>Cancel</button>
          <button className="primary" type="submit" disabled={pin.length < 4}>Unlock</button>
        </div>
        {err && <p className="banner low">{err}</p>}
      </form>
    </div>
  );
}
