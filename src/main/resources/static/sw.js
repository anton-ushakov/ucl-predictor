// Сервис-воркер веб-версии. Нужен, чтобы iPhone и Android считали сайт приложением и
// чтобы оболочка открывалась без сети. Данные (/api) не кэшируются никогда: счёт и
// прогнозы всегда свежие. Оболочка — «сначала сеть»: новая версия видна сразу после
// обновления сервера, а копия нужна только на случай, когда связи нет.

const CACHE = "shaurma-web-v2";
const SHELL = ["/", "/index.html", "/app.css", "/app.js", "/manifest.json",
  "/icons/icon-192.png", "/fonts/golos_text_regular.ttf", "/fonts/golos_text_semibold.ttf",
  "/fonts/oswald_semibold.ttf"];

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener("activate", (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener("fetch", (event) => {
  const url = new URL(event.request.url);
  if (event.request.method !== "GET" || url.origin !== location.origin || url.pathname.startsWith("/api/")) {
    return; // запросы к серверу идут мимо
  }
  event.respondWith(
    fetch(event.request)
      .then((res) => {
        if (res.ok) {
          const copy = res.clone();
          caches.open(CACHE).then((c) => c.put(event.request, copy));
        }
        return res;
      })
      .catch(() => caches.match(event.request).then((hit) => hit || caches.match("/index.html")))
  );
});

// ------------------------------------------------------------------ оповещения

// Сервер шлёт {title, body, url, tag}: url — экран веб-версии, куда вести по нажатию
self.addEventListener("push", (event) => {
  let data = {};
  try {
    data = event.data ? event.data.json() : {};
  } catch (_) {
    data = { body: event.data ? event.data.text() : "" };
  }
  event.waitUntil(self.registration.showNotification(data.title || "Шаурма-лига", {
    body: data.body || "",
    icon: "/icons/icon-192.png",
    badge: "/icons/icon-192.png",
    tag: data.tag,
    data: { url: data.url || "/" },
  }));
});

// Нажали оповещение: открытый сайт переводим на нужный экран, закрытый — открываем сразу там
self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  const url = new URL((event.notification.data && event.notification.data.url) || "/", self.location.origin).href;
  event.waitUntil(self.clients.matchAll({ type: "window", includeUncontrolled: true }).then((list) => {
    for (const client of list) {
      if (new URL(client.url).origin === self.location.origin) {
        client.postMessage({ open: url });
        return client.focus();
      }
    }
    return self.clients.openWindow(url);
  }));
});
