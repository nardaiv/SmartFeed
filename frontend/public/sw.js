// Service worker for Web Push from the cloud server (only registered by the cloud build).
self.addEventListener("push", (event) => {
  let m = {};
  try { m = event.data ? event.data.json() : {}; } catch { m = { body: event.data && event.data.text() }; }
  event.waitUntil(
    self.registration.showNotification(m.title || "Pet feeder", {
      body: m.body || "",
      tag: m.device_id || "petfeeder",   // replaces the previous alert for the same feeder
      data: { url: "/" },
    }),
  );
});

self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  event.waitUntil(
    self.clients.matchAll({ type: "window" }).then((wins) => {
      const open = wins.find((w) => "focus" in w);
      return open ? open.focus() : self.clients.openWindow(event.notification.data.url);
    }),
  );
});
