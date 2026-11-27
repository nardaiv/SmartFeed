// Web Push subscription for the cloud build (the server sends via VAPID; public/sw.js shows it).

function urlBase64ToBytes(b64: string): Uint8Array<ArrayBuffer> {
  const pad = "=".repeat((4 - (b64.length % 4)) % 4);
  const raw = atob((b64 + pad).replace(/-/g, "+").replace(/_/g, "/"));
  return Uint8Array.from(raw, (c) => c.charCodeAt(0));
}

export function pushSupported(): boolean {
  return "serviceWorker" in navigator && "PushManager" in window;
}

/** Ask permission, subscribe this browser and register it with the cloud server. */
export async function enablePush(): Promise<string> {
  if (!pushSupported()) throw new Error("this browser has no Web Push support");
  const { public_key } = await fetch("/api/v1/push/vapid").then((r) => r.json());
  if (!public_key) throw new Error("push is not configured on this server (VAPID keys)");
  if ((await Notification.requestPermission()) !== "granted") throw new Error("notification permission denied");
  const reg = await navigator.serviceWorker.register("/sw.js");
  const sub =
    (await reg.pushManager.getSubscription()) ??
    (await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: urlBase64ToBytes(public_key) }));
  const res = await fetch("/api/v1/push/targets", {
    method: "POST", credentials: "include", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ kind: "webpush", value: JSON.stringify(sub) }),
  });
  if (!res.ok) throw new Error(`server refused the subscription (${res.status})`);
  return "Push notifications enabled on this browser";
}
