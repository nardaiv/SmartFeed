// Cloud sign-in helpers (cloud build only). Google sign-in uses the Google Identity Services button:
// Google hands us an ID token, the server verifies it and opens the same session as email/password.

export interface PublicConfig { googleClientId: string; signupEnabled: boolean }

export async function fetchPublicConfig(): Promise<PublicConfig> {
  try {
    const res = await fetch("/api/v1/config");
    if (res.ok) return await res.json();
  } catch { /* older server or offline: fall back to email/password only */ }
  return { googleClientId: "", signupEnabled: true };
}

/** Sends the Google ID token to the server. Returns null on success, else a message for the user. */
export async function googleLogin(idToken: string): Promise<string | null> {
  const res = await fetch("/api/v1/auth/google", {
    method: "POST", credentials: "include",
    headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id_token: idToken }),
  });
  if (res.ok) return null;
  return (await res.json().catch(() => ({}))).error ?? `HTTP ${res.status}`;
}

// ---- Google Identity Services (loaded on demand, never in the device build) ----

interface GsiApi {
  initialize(o: { client_id: string; callback: (r: { credential: string }) => void; ux_mode?: string }): void;
  renderButton(el: HTMLElement, o: Record<string, unknown>): void;
}
declare global { interface Window { google?: { accounts: { id: GsiApi } } } }

let gsi: Promise<GsiApi> | null = null;

export function loadGoogle(): Promise<GsiApi> {
  gsi ??= new Promise((resolve, reject) => {
    if (window.google) return resolve(window.google.accounts.id);
    const s = document.createElement("script");
    s.src = "https://accounts.google.com/gsi/client";
    s.async = true;
    s.onload = () => (window.google ? resolve(window.google.accounts.id) : reject(new Error("Google script missing")));
    s.onerror = () => { gsi = null; reject(new Error("Could not load Google sign-in")); };
    document.head.appendChild(s);
  });
  return gsi;
}
