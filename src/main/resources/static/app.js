// Веб-версия «Шаурма-лиги»: для iPhone и всех, кто не ставит APK.
//
// Без сборки и без библиотек: один модуль, экраны рисуются строками HTML. Данные — те же
// запросы /api, что и у приложения для Android, с того же сервера, поэтому всё общее:
// прогнозы, таблицы, чат. Вход хранится в localStorage этого браузера.

const app = document.getElementById("app");
const tabs = document.getElementById("tabs");
const MOSCOW = "Europe/Moscow";

// ------------------------------------------------------------------ сервер

const store = {
  get token() { return localStorage.getItem("token"); },
  set token(v) { v ? localStorage.setItem("token", v) : localStorage.removeItem("token"); },
  get name() { return localStorage.getItem("username") || ""; },
  set name(v) { v ? localStorage.setItem("username", v) : localStorage.removeItem("username"); },
  get group() { const v = localStorage.getItem("groupId"); return v ? Number(v) : null; },
  set group(v) { v ? localStorage.setItem("groupId", String(v)) : localStorage.removeItem("groupId"); },
};

async function api(method, path, body) {
  const headers = { Accept: "application/json" };
  if (store.token) headers.Authorization = "Bearer " + store.token;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  let res;
  try {
    res = await fetch("/api" + path, {
      method, headers, cache: "no-store",
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch (_) {
    throw new Error("Нет связи с сервером. Проверьте интернет.");
  }
  if (res.status === 401 && store.token) {
    // вход сбросили на другом устройстве или владелец сбросил PIN
    signOut();
    throw new Error("Вход устарел — войдите заново.");
  }
  if (!res.ok) {
    let message = null;
    try { message = (await res.json()).message; } catch (_) { /* не JSON */ }
    throw new Error(message || `Ошибка сервера (${res.status})`);
  }
  const text = await res.text();
  return text ? JSON.parse(text) : null;
}

// ------------------------------------------------------------------ мелочи

const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) =>
  ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const withBadge = (badge, name) => (badge ? `${badge} ${name}` : name);

const fmt = (iso, opts) => {
  try { return new Intl.DateTimeFormat("ru-RU", { timeZone: MOSCOW, ...opts }).format(new Date(iso)); }
  catch (_) { return ""; }
};
const dayMonth = (iso) => fmt(iso, { day: "numeric", month: "long" });
const time = (iso) => fmt(iso, { hour: "2-digit", minute: "2-digit" });
const dayTime = (iso) => `${fmt(iso, { day: "numeric", month: "short", weekday: "short" })}, ${time(iso)}`;

function roundTitle(r) {
  let dates = "";
  if (r.firstKickoff) {
    const a = dayMonth(r.firstKickoff);
    const b = r.lastKickoff ? dayMonth(r.lastKickoff) : a;
    const sameMonth = r.lastKickoff
      && fmt(r.firstKickoff, { month: "long" }) === fmt(r.lastKickoff, { month: "long" });
    // «8 — 9 декабря», как в приложении; через границу месяца — обе даты целиком
    dates = a === b ? a : sameMonth ? `${fmt(r.firstKickoff, { day: "numeric" })} — ${b}` : `${a} — ${b}`;
  } else {
    dates = dayMonth(r.week + "T12:00:00Z");
  }
  return r.title ? `${dates} · ${r.title}` : dates;
}

function points(n) {
  const t = Math.abs(n) % 100;
  const w = t >= 11 && t <= 14 ? "баллов" : n % 10 === 1 ? "балл" : (n % 10 >= 2 && n % 10 <= 4) ? "балла" : "баллов";
  return `${n} ${w}`;
}

function percent(share) {
  if (share <= 0) return "0%";
  if (share >= 1) return "100%";
  const v = Math.round(share * 100);
  return v < 1 ? "<1%" : v > 99 ? ">99%" : `${v}%`;
}

const spinner = () => { app.innerHTML = '<div class="spinner" role="status" aria-label="Загрузка"></div>'; };
const errorBox = (e) => `<div class="error">${esc(e.message || e)}</div>`;

function head(title, sub, back) {
  return `<div class="head">
    ${back ? `<button class="back" aria-label="Назад" onclick="history.back()">‹</button>` : ""}
    <div class="grow"><h1>${esc(title)}</h1>${sub ? `<p class="sub">${esc(sub)}</p>` : ""}</div>
  </div>`;
}

// Опрос, пока экран открыт: при смене экрана останавливается сам
let timer = null;
function every(ms, fn) {
  clearInterval(timer);
  timer = setInterval(() => { if (!document.hidden) fn(); }, ms);
}

// ------------------------------------------------------------------ оповещения

// iPhone даёт оповещения только сайту, добавленному на экран «Домой» и открытому оттуда
const isIos = /iPhone|iPad|iPod/.test(navigator.userAgent)
  || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
const standalone = window.matchMedia("(display-mode: standalone)").matches || navigator.standalone === true;
const pushSupported = "serviceWorker" in navigator && "PushManager" in window && "Notification" in window;

function urlKey(b64) {
  const s = (b64 + "=".repeat((4 - (b64.length % 4)) % 4)).replace(/-/g, "+").replace(/_/g, "/");
  return Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
}

async function pushSubscription() {
  if (!pushSupported) return null;
  const reg = await navigator.serviceWorker.ready;
  return reg.pushManager.getSubscription();
}

async function sendSubscription(sub) {
  const json = sub.toJSON();
  await api("POST", "/webpush/subscribe", {
    endpoint: json.endpoint, p256dh: json.keys.p256dh, auth: json.keys.auth, origin: location.origin,
  });
}

/** Включить оповещения: только по нажатию — iPhone иначе не спросит разрешения. */
async function enablePush() {
  const permission = await Notification.requestPermission();
  if (permission !== "granted") {
    throw new Error("Оповещения запрещены. Разрешить их можно в настройках телефона для этого сайта.");
  }
  const reg = await navigator.serviceWorker.ready;
  let sub = await reg.pushManager.getSubscription();
  if (!sub) {
    const { publicKey } = await api("GET", "/webpush/key");
    sub = await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: urlKey(publicKey) });
  }
  await sendSubscription(sub);
}

async function disablePush() {
  const sub = await pushSubscription();
  if (!sub) return;
  try { await api("DELETE", "/webpush/subscribe", { endpoint: sub.endpoint }); } catch (_) { /* всё равно отписываемся */ }
  await sub.unsubscribe();
}

/** Что сказать про оповещения: null — всё включено, говорить не о чем. */
async function pushState() {
  if (!pushSupported) {
    return isIos && !standalone ? "ios-install" : "unsupported";
  }
  if (Notification.permission === "denied") return "denied";
  const sub = await pushSubscription();
  return sub && Notification.permission === "granted" ? "on" : "off";
}

// ------------------------------------------------------------------ вход

function signOut() {
  // вход уже недействителен: просто отписываем браузер, сервер узнает об этом сам
  pushSubscription().then((sub) => sub && sub.unsubscribe()).catch(() => {});
  store.token = null;
  store.group = null;
  tabs.hidden = true;
  location.hash = "#/";
}

async function showLogin(message) {
  tabs.hidden = true;
  clearInterval(timer);
  let simple = true;
  try { simple = (await api("GET", "/config")).authMode === "SIMPLE"; } catch (_) { /* считаем простым */ }
  let registering = false;
  const draw = (err) => {
    app.innerHTML = `
      ${head("Шаурма-лига", "Прогнозы на футбол с друзьями. Проигравший тура покупает шаурму.")}
      ${message ? `<div class="note">${esc(message)}</div>` : ""}
      ${err ? errorBox(err) : ""}
      <form id="login" class="card" autocomplete="on">
        <label for="u">Имя в лиге</label>
        <input id="u" type="text" autocomplete="username" required value="${esc(store.name)}">
        <label for="p">${simple ? "PIN-код" : "Пароль"}</label>
        <input id="p" type="password" ${simple ? 'inputmode="numeric"' : ""}
               autocomplete="${registering ? "new-password" : "current-password"}" required>
        <button class="btn" type="submit">${registering ? "Создать учётную запись" : "Войти"}</button>
        ${simple ? `<button class="btn quiet" type="button" id="mode">
          ${registering ? "У меня уже есть вход" : "Я новенький — создать вход"}</button>` : ""}
      </form>
      <p class="small">Имя и ${simple ? "PIN" : "пароль"} — те же, что в приложении для Android.
      Чтобы открыть лигу как приложение на iPhone: «Поделиться» → «На экран „Домой“».</p>`;
    const mode = document.getElementById("mode");
    if (mode) mode.onclick = () => { registering = !registering; draw(); };
    document.getElementById("login").onsubmit = async (e) => {
      e.preventDefault();
      const username = document.getElementById("u").value.trim();
      const secret = document.getElementById("p").value;
      try {
        const res = simple
          ? await api("POST", registering ? "/auth/simple/register" : "/auth/simple/login", { username, pin: secret })
          : await api("POST", "/auth/login", { username, password: secret });
        if (!res || !res.token) throw new Error(res && res.message ? res.message : "Сервер не выдал вход");
        store.token = res.token;
        store.name = res.username;
        if (res.mustSetPin) return showSetPin();
        route();
      } catch (err) { draw(err); }
    };
  };
  draw();
}

function showSetPin(err) {
  tabs.hidden = true;
  app.innerHTML = `
    ${head("Новый PIN-код", "PIN ещё не задан или его сбросили. Придумайте новый — им же входите в приложении.")}
    ${err ? errorBox(err) : ""}
    <form id="pin" class="card">
      <label for="p1">PIN-код</label><input id="p1" type="password" inputmode="numeric" autocomplete="new-password" required>
      <label for="p2">Ещё раз</label><input id="p2" type="password" inputmode="numeric" autocomplete="new-password" required>
      <button class="btn" type="submit">Сохранить</button>
    </form>`;
  document.getElementById("pin").onsubmit = async (e) => {
    e.preventDefault();
    const a = document.getElementById("p1").value;
    if (a !== document.getElementById("p2").value) return showSetPin(new Error("PIN-коды не совпадают"));
    try {
      const res = await api("POST", "/auth/simple/pin", { pin: a });
      if (res && res.token) store.token = res.token;
      route();
    } catch (er) { showSetPin(er); }
  };
}

// ------------------------------------------------------------------ группа

async function currentGroup() {
  const groups = await api("GET", "/groups");
  if (!groups.length) return null;
  const chosen = groups.find((g) => g.id === store.group)
    || groups.find((g) => g.primary) || groups[0];
  store.group = chosen.id;
  return { group: chosen, groups };
}

async function noGroup() {
  let invites = [];
  try { invites = await api("GET", "/invitations"); } catch (_) { /* старый сервер */ }
  app.innerHTML = `
    ${head("Пока без группы", store.name)}
    ${invites.length ? invites.map((i) => `
      <div class="card"><div class="row"><div class="grow"><b>${esc(i.groupName)}</b>
        <div class="small">${esc(i.message || "Вас зовут в группу")}</div></div>
        ${i.canDecide ? `<button class="btn" style="width:auto;margin:0" data-accept="${i.id}">Вступить</button>` : ""}
      </div></div>`).join("")
    : `<div class="empty">Попросите владельца группы позвать вас — приглашение появится здесь.</div>`}`;
  app.querySelectorAll("[data-accept]").forEach((b) => {
    b.onclick = async () => {
      try { await api("POST", `/requests/${b.dataset.accept}/accept`); route(); }
      catch (e) { app.insertAdjacentHTML("afterbegin", errorBox(e)); }
    };
  });
}

// ------------------------------------------------------------------ туры

function statusPill(r) {
  if (r.cancelled) return '<span class="pill chili">аннулирован</span>';
  switch (r.status) {
    case "IN_PROGRESS": return '<span class="pill live">идёт</span>';
    case "FINISHED": return '<span class="pill done">сыгран</span>';
    case "NO_PREDICTIONS": return '<span class="pill done">без прогнозов</span>';
    default: return r.openForMe > 0 ? '<span class="pill">ждёт прогноза</span>' : '<span class="pill">скоро</span>';
  }
}

async function showRounds() {
  spinner();
  const ctx = await currentGroup();
  if (!ctx) return noGroup();
  const { group } = ctx;
  const rounds = (await api("GET", `/groups/${group.id}/rounds`)).filter((r) => r.matches > 0 || r.cancelled);
  const active = rounds.filter((r) => r.status === "UPCOMING" || r.status === "IN_PROGRESS")
    .sort((a, b) => (a.firstKickoff || a.week).localeCompare(b.firstKickoff || b.week));
  const played = rounds.filter((r) => r.status === "FINISHED" || r.status === "NO_PREDICTIONS")
    .sort((a, b) => (b.firstKickoff || b.week).localeCompare(a.firstKickoff || a.week)).slice(0, 12);
  const card = (r) => `
    <a class="card ${r.cancelled ? "cancelled" : r.status === "IN_PROGRESS" ? "live" : r.openForMe > 0 ? "open" : ""}"
       href="#/round/${esc(r.week)}">
      <div class="row"><div class="grow"><b>${esc(roundTitle(r))}</b></div>${statusPill(r)}</div>
      <div class="small">${[
        r.competitions && r.competitions.length ? r.competitions.join(", ") : null,
        `матчей ${r.matches}`,
        r.status === "UPCOMING" || r.status === "IN_PROGRESS"
          ? (r.openForMe > 0 ? `ждут вашего прогноза: ${r.openForMe}` : r.predictedByMe > 0 ? "ваш прогноз сдан" : null)
          : null,
        r.memberCount ? `сдали ${r.membersPredicted} из ${r.memberCount}` : null,
        r.winner ? `победитель: ${r.winner}` : null,
        r.friendly ? "товарищеский" : null,
      ].filter(Boolean).map(esc).join(" · ")}</div>
      ${r.opensForMembers ? `<div class="small">Участники увидят тур с ${esc(fmt(r.opensForMembers, { day: "numeric", month: "short" }))}, ${esc(time(r.opensForMembers))}</div>` : ""}
    </a>`;
  const push = await pushState().catch(() => "unsupported");
  const pushNote = push === "off" && !localStorage.getItem("pushAsked")
    ? `<div class="note">Включите оповещения — напомним о туре и покажем итоги.
        <button class="btn" id="pushOn">Включить оповещения</button></div>`
    : push === "ios-install" && !localStorage.getItem("iosHint")
    ? `<div class="note">Чтобы приходили оповещения, добавьте лигу на экран «Домой»: «Поделиться» →
        «На экран „Домой“», и откройте её оттуда. <button class="btn quiet" id="iosOk">Понятно</button></div>`
    : "";
  app.innerHTML = `
    ${head(group.name, store.name)}
    ${pushNote}
    ${active.length ? active.map(card).join("") : '<div class="empty">Новых туров пока нет.</div>'}
    ${played.length ? `<h2>Сыгранные</h2>${played.map(card).join("")}` : ""}`;
  const on = document.getElementById("pushOn");
  if (on) on.onclick = async () => {
    localStorage.setItem("pushAsked", "1");
    try { await enablePush(); showRounds(); }
    catch (e) { app.insertAdjacentHTML("afterbegin", errorBox(e)); }
  };
  const ok = document.getElementById("iosOk");
  if (ok) ok.onclick = () => { localStorage.setItem("iosHint", "1"); showRounds(); };
}

// --------------------------------------------------------------- один тур

// введённые, но не сохранённые цифры: обновление экрана их не стирает
const drafts = {};

function matchCard(m, canSubmit) {
  const finished = m.status === "FINISHED" && m.homeScore != null;
  const live = m.status === "LIVE" && m.liveHome != null;
  const score = finished ? `<div class="score num">${m.homeScore}:${m.awayScore}</div>`
    : live ? `<div class="score num live">${m.liveHome}:${m.liveAway}</div>`
    : `<div class="score num pending">${esc(time(m.kickoffAt))}</div>`;
  const crest = (src) => (src ? `<img src="${esc(src)}" alt="" loading="lazy">` : "");
  const meta = [m.competition, dayTime(m.kickoffAt), live ? "идёт" : null,
    m.cancelled ? "аннулирован" : null].filter(Boolean).map(esc).join(" · ");

  let mine = "";
  if (m.mine) {
    const pts = m.mine.points != null ? ` · <span class="pts">+${m.mine.points}</span>` : "";
    mine = `<div class="mine">Ваш прогноз: <b class="num">${m.mine.homeGoals}:${m.mine.awayGoals}</b>${pts}</div>`;
  } else if (m.open && canSubmit) {
    const d = drafts[m.matchId] || {};
    mine = `<div class="guess">
      <input inputmode="numeric" pattern="[0-9]*" maxlength="2" aria-label="Голы: ${esc(m.homeTeam)}"
             data-match="${m.matchId}" data-side="h" value="${esc(d.h ?? "")}">
      <span class="num">:</span>
      <input inputmode="numeric" pattern="[0-9]*" maxlength="2" aria-label="Голы: ${esc(m.awayTeam)}"
             data-match="${m.matchId}" data-side="a" value="${esc(d.a ?? "")}">
    </div>`;
  } else if (!m.mine && !m.open && !finished && !live) {
    mine = '<div class="mine small">Приём прогнозов на этот матч закрыт.</div>';
  }

  let others = "";
  if (m.othersVisible && m.others && m.others.length) {
    others = `<div class="others">${m.others.map((o) =>
      `${esc(withBadge(o.badge, o.username))} <b class="num">${o.homeGoals}:${o.awayGoals}</b>${
        o.points != null && o.points > 0 ? ` <span class="pts">+${o.points}</span>` : ""}${o.joker ? " 🃏" : ""}`
    ).join(" · ")}</div>`;
  } else if (m.othersSummary) {
    others = `<div class="others">${esc(m.othersSummary)}</div>`;
  }

  return `<div class="card match ${live ? "live" : m.open && !m.mine ? "open" : ""} ${m.cancelled ? "cancelled" : ""}">
    <div class="meta">${meta}</div>
    <div class="teams">
      <div class="team">${crest(m.homeCrest)}<span>${esc(m.homeTeam)}</span></div>
      ${score}
      <div class="team away">${crest(m.awayCrest)}<span>${esc(m.awayTeam)}</span></div>
    </div>
    ${mine}${others}
  </div>`;
}

function standingsHtml(v) {
  if (!v.standings || !v.standings.length) {
    return '<div class="empty">Таблица появится, когда сыграют первые матчи с прогнозами.</div>';
  }
  const chance = {};
  (v.chances || []).forEach((c) => { chance[c.userId] = c; });
  const rows = v.standings.map((r) => {
    const mark = r.outOfCompetition ? '<span class="small">вне конкурса</span>'
      : r.winner && v.friendly ? '<span class="gold small">победитель тура</span>'
      : v.friendly ? ""
      : r.winner ? '<span class="gold small">получает шаурму</span>'
      : r.loser ? '<span class="chili small">покупает шаурму</span>' : "";
    const c = chance[r.userId];
    const odds = c ? `<div class="small">${c.lose == null
      ? `шанс выиграть ${percent(c.win)}`
      : `выиграть ${percent(c.win)} · проиграть ${percent(c.lose)}`}</div>` : "";
    return `<div class="line ${r.winner ? "win" : r.loser && !v.friendly ? "lose" : ""}">
      <div class="place num">${r.place}</div>
      <div class="who"><div class="name">${esc(withBadge(r.badge, r.username))}</div>
        ${mark}${odds}${r.tiebreak ? `<div class="small">${esc(r.tiebreak)}</div>` : ""}</div>
      ${r.livePoints ? `<span class="pitch num">+${r.livePoints}</span>` : ""}
      <div class="total num">${r.points}</div>
    </div>`;
  }).join("");
  return `<div class="card standings">${rows}</div>
    ${v.chances && v.chances.length ? `<p class="small">Шансы — оставшиеся матчи тура разыграны тысячи раз по
      правилам группы. Кто сильнее, сервер судит по прогнозам участников.</p>` : ""}
    ${v.tiebreakNote ? `<div class="note">${esc(v.tiebreakNote)}</div>` : ""}
    <p class="small">${esc(v.note || "")}</p>`;
}

async function showRound(week) {
  spinner();
  const ctx = await currentGroup();
  if (!ctx) return noGroup();
  const gid = ctx.group.id;
  let tab = sessionStorage.getItem("roundTab") || "matches";
  let message = null;
  let view = await api("GET", `/groups/${gid}/rounds/${week}`);

  const draw = () => {
    const open = view.canSubmit && view.matches.some((m) => m.open && !m.mine);
    app.innerHTML = `
      ${head(roundTitle(view), `${ctx.group.name}${view.friendly ? " · товарищеский" : ""}`, true)}
      ${message ? message : ""}
      <div class="seg" role="tablist">
        <button role="tab" class="${tab === "matches" ? "on" : ""}" data-tab="matches">Матчи</button>
        <button role="tab" class="${tab === "table" ? "on" : ""}" data-tab="table">Таблица</button>
      </div>
      ${tab === "matches"
        ? `${view.liveMatches ? `<p class="small pitch">Идут матчи: ${view.liveMatches}. Экран обновляется сам.</p>` : ""}
           ${view.matches.map((m) => matchCard(m, view.canSubmit)).join("")}
           ${open ? `<button class="btn sticky" id="save">Сохранить прогноз</button>
             <p class="small">${esc(view.submitWarning || "")}</p>` : ""}`
        : standingsHtml(view)}`;
    app.querySelectorAll(".seg button").forEach((b) => {
      b.onclick = () => { tab = b.dataset.tab; sessionStorage.setItem("roundTab", tab); draw(); };
    });
    app.querySelectorAll(".guess input").forEach((inp) => {
      inp.oninput = () => {
        inp.value = inp.value.replace(/\D/g, "").slice(0, 2);
        const d = drafts[inp.dataset.match] || (drafts[inp.dataset.match] = {});
        d[inp.dataset.side] = inp.value;
      };
    });
    const save = document.getElementById("save");
    if (save) save.onclick = submit;
  };

  async function submit() {
    const predictions = [];
    for (const m of view.matches) {
      if (!m.open || m.mine) continue;
      const d = drafts[m.matchId];
      if (d && d.h !== undefined && d.h !== "" && d.a !== undefined && d.a !== "") {
        predictions.push({ matchId: m.matchId, homeGoals: Number(d.h), awayGoals: Number(d.a) });
      }
    }
    if (!predictions.length) {
      message = errorBox("Заполните счёт хотя бы одного матча.");
      return draw();
    }
    const list = predictions.map((p) => {
      const m = view.matches.find((x) => x.matchId === p.matchId);
      return `${m.homeTeam} — ${m.awayTeam}: ${p.homeGoals}:${p.awayGoals}`;
    }).join("\n");
    if (!confirm(`Сохранить прогноз?\n\n${list}\n\nПосле сохранения изменить его нельзя.`)) return;
    try {
      const res = await api("POST", `/groups/${gid}/rounds/${week}/predictions`, { confirmed: true, predictions });
      predictions.forEach((p) => delete drafts[p.matchId]);
      message = `<div class="ok">${esc(res.message || "Прогноз сохранён")}</div>`;
      view = await api("GET", `/groups/${gid}/rounds/${week}`);
    } catch (e) {
      message = errorBox(e);
    }
    draw();
    window.scrollTo({ top: 0, behavior: "smooth" });
  }

  draw();
  // Пока идут матчи (или уже должны идти), тур обновляется раз в минуту
  every(60000, async () => {
    const now = Date.now();
    const playing = view.liveMatches > 0 || view.matches.some((m) => m.status === "LIVE"
      || (m.status === "SCHEDULED" && Date.parse(m.kickoffAt) < now && now - Date.parse(m.kickoffAt) < 4 * 3600e3));
    if (!playing || document.activeElement?.tagName === "INPUT") return;
    try { view = await api("GET", `/groups/${gid}/rounds/${week}`); draw(); } catch (_) { /* в следующий раз */ }
  });
}

// --------------------------------------------------------------- общий зачёт

// те же цвета линий, что в приложении: игрок узнаёт себя на обоих
const LINE_COLORS = ["#1F6F4A", "#CB4B3F", "#3C6FB5", "#D79A25", "#7A4FA3", "#3E8E8A"];
const shortWeek = (iso) => { const [, m, d] = iso.split("-"); return `${Number(d)}.${Number(m)}`; };

/** Среднее нарастающим итогом: пропущенный тур не тянет вниз. */
function runningAverage(pointsList, weeks) {
  let sum = 0, played = 0;
  const out = [];
  for (let i = 0; i < weeks; i++) {
    const p = pointsList[i];
    if (p != null) { sum += p; played++; }
    out.push(played ? sum / played : null);
  }
  return out;
}

/**
 * График по турам: линия на игрока. Точки нажимаются — под графиком подпись с цифрами.
 * series: [{name, values: [число|null по турам], note(i) → текст подписи}]
 */
function chartHtml(id, weeks, series) {
  const W = 320, H = 150, P = 8;
  const all = series.flatMap((s) => s.values.filter((v) => v != null));
  const top = Math.max(1, ...all);
  const x = (i) => P + (W - 2 * P) * (weeks.length === 1 ? 0.5 : i / (weeks.length - 1));
  const y = (v) => P + (H - 2 * P) * (1 - v / top);
  const grid = [0, 0.5, 1].map((f) =>
    `<line x1="0" x2="${W}" y1="${P + (H - 2 * P) * f}" y2="${P + (H - 2 * P) * f}" stroke="var(--rule)" stroke-width="1"/>`).join("");
  const lines = series.map((s, k) => {
    const color = LINE_COLORS[k % LINE_COLORS.length];
    const pts = s.values.map((v, i) => (v == null ? null : [x(i), y(v)]));
    const d = pts.filter(Boolean).map((p, j) => `${j ? "L" : "M"}${p[0].toFixed(1)},${p[1].toFixed(1)}`).join(" ");
    const dots = pts.map((p, i) => (p ? `<circle cx="${p[0].toFixed(1)}" cy="${p[1].toFixed(1)}" r="3" fill="${color}"/>
      <circle cx="${p[0].toFixed(1)}" cy="${p[1].toFixed(1)}" r="11" fill="transparent" data-k="${k}" data-i="${i}" style="cursor:pointer"/>` : "")).join("");
    return `<path d="${d}" fill="none" stroke="${color}" stroke-width="${k === 0 ? 2.6 : 2}" stroke-linejoin="round" opacity="${k === 0 ? 1 : 0.8}"/>${dots}`;
  }).join("");
  const legend = series.map((s, k) =>
    `<span style="white-space:nowrap"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:${LINE_COLORS[k % LINE_COLORS.length]}"></span> ${esc(s.legend || s.name)}</span>`).join(" &nbsp; ");
  return `<div class="card" id="${id}">
    <svg viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="График по турам">${grid}${lines}</svg>
    <div class="row small"><span class="grow">${esc(shortWeek(weeks[0]))}</span><span>${esc(shortWeek(weeks[weeks.length - 1]))}</span></div>
    <div class="small" data-caption style="min-height:1.4em;margin-top:6px"></div>
    <div class="small" style="margin-top:6px;line-height:1.8">${legend}</div>
  </div>`;
}

function bindChart(id, series) {
  const box = document.getElementById(id);
  if (!box) return;
  box.addEventListener("click", (e) => {
    const k = e.target.dataset.k, i = e.target.dataset.i;
    const caption = box.querySelector("[data-caption]");
    if (k === undefined) { caption.textContent = ""; return; }
    const s = series[Number(k)];
    caption.innerHTML = `<b style="color:${LINE_COLORS[Number(k) % LINE_COLORS.length]}">${esc(s.note(Number(i)))}</b>`;
  });
}

async function showTable(seasonParam) {
  spinner();
  const ctx = await currentGroup();
  if (!ctx) return noGroup();
  const gid = ctx.group.id;
  let seasons = null;
  try { seasons = await api("GET", `/groups/${gid}/seasons`); } catch (_) { /* старый сервер */ }
  const chosen = seasonParam != null ? seasonParam : (seasons && seasons.currentId != null ? seasons.currentId : null);
  const q = chosen != null ? `?seasonId=${chosen}` : "";
  const [rows, form, history] = await Promise.all([
    api("GET", `/groups/${gid}/leaderboard${q}`),
    api("GET", `/groups/${gid}/form${q}`).catch(() => null),
    api("GET", `/groups/${gid}/history`).catch(() => []),
  ]);

  // туры сезона для истории: от его начала до начала следующего
  let from = null, to = null;
  if (seasons && chosen && chosen !== 0) {
    const sorted = [...seasons.seasons].sort((a, b) => a.startWeek.localeCompare(b.startWeek));
    const at = sorted.findIndex((x) => x.id === chosen);
    if (at >= 0) { from = sorted[at].startWeek; to = sorted[at + 1] ? sorted[at + 1].startWeek : null; }
  }
  const rounds = history.filter((h) => (!from || h.week >= from) && (!to || h.week < to))
    .sort((a, b) => b.week.localeCompare(a.week));

  const chips = seasons && seasons.seasons.length ? `<div class="seg" style="overflow-x:auto">
    ${seasons.seasons.map((x) => `<button data-season="${x.id}" class="${x.id === chosen ? "on" : ""}">${esc(x.name)}</button>`).join("")}
    <button data-season="0" class="${chosen === 0 ? "on" : ""}">Всё время</button></div>` : "";

  let charts = "";
  let formSeries = [], avgSeries = [];
  if (form && form.weeks && form.weeks.length >= 2 && form.lines.length) {
    formSeries = form.lines.map((l) => ({
      name: withBadge(l.badge, l.username), values: l.totals,
      legend: `${l.username} ${l.total}`,
      note: (i) => `${l.username}, ${shortWeek(form.weeks[i])}: ${points(l.totals[i])} всего` +
        (l.points[i] != null ? `, за тур ${l.points[i]}` : ", в туре не играл"),
    }));
    avgSeries = form.lines.map((l) => {
      const avg = runningAverage(l.points, form.weeks.length);
      const last = avg.filter((v) => v != null).pop();
      return {
        name: l.username, values: avg,
        legend: `${l.username} ${last == null ? "—" : last.toFixed(1).replace(".", ",")}`,
        note: (i) => `${l.username}, ${shortWeek(form.weeks[i])}: в среднем ${avg[i].toFixed(1).replace(".", ",")}` +
          (l.points[i] != null ? `, за тур ${l.points[i]}` : ", в туре не играл"),
      };
    });
    charts = `<h2>Как идёт сезон</h2>${chartHtml("chartTotal", form.weeks, formSeries)}
      <h2>Средний балл за тур</h2>${chartHtml("chartAvg", form.weeks, avgSeries)}`;
  }

  const historyHtml = rounds.length ? `<h2>Сыгранные туры</h2>${rounds.map((h) => {
    const win = h.rows.filter((r) => r.winner).map((r) => withBadge(r.badge, r.username));
    const best = h.rows.length ? h.rows[0].points : 0;
    return `<a class="card" href="#/round/${esc(h.week)}">
      <div class="row"><div class="grow"><b>${esc(dayMonth(h.week + "T12:00:00Z"))}</b></div>
        <span class="num">${best}</span></div>
      <div class="small">${win.length ? `победил ${esc(win.join(", "))}` : ""}${
        h.buyers && h.buyers.length ? ` · 🌯 покупает ${esc(h.buyers.join(", "))}` : ""}</div></a>`;
  }).join("")}` : "";

  app.innerHTML = `
    ${head("Общий зачёт", ctx.group.name)}
    ${chips}
    ${rows.length ? `<div class="card standings">${rows.map((r) => `
      <div class="line ${r.leader ? "win" : ""}">
        <div class="place num">${r.place}</div>
        <div class="who"><div class="name">${esc(withBadge(r.badge, r.username))}${r.leader ? " 🟨" : ""}</div>
          <div class="small">туров ${r.rounds} · точных ${r.exactScores} · побед ${r.wins} · шаурм куплено ${r.losses}</div></div>
        <div class="total num">${r.totalPoints}</div>
      </div>`).join("")}</div>`
    : '<div class="empty">Общий зачёт появится после первого завершённого тура.</div>'}
    ${charts}
    ${historyHtml}`;
  app.querySelectorAll("[data-season]").forEach((b) => {
    b.onclick = () => showTable(Number(b.dataset.season)).catch((e) => { app.innerHTML = errorBox(e); });
  });
  bindChart("chartTotal", formSeries);
  bindChart("chartAvg", avgSeries);
}

// --------------------------------------------------------------- голосования

async function showPolls(err) {
  spinner();
  const ctx = await currentGroup();
  if (!ctx) return noGroup();
  const gid = ctx.group.id;
  const view = await api("GET", `/groups/${gid}/polls`);
  const pollCard = (p) => {
    const voted = p.myVote != null;
    const result = p.voted ? `<div class="row small" style="margin-top:8px">
        <span class="grow pitch">за ${p.yes} (${p.yesPercent}%)</span>
        <span class="chili">против ${p.no} (${p.noPercent}%)</span></div>
        <div style="display:flex;height:6px;border-radius:3px;overflow:hidden;background:var(--rule);margin-top:4px">
          <div style="width:${p.yesPercent}%;background:var(--pitch)"></div>
          <div style="width:${p.noPercent}%;background:var(--chili)"></div></div>` : "";
    const voters = p.voters && p.voters.length ? `<div class="others">${p.voters.map((v) =>
      `${esc(withBadge(v.badge, v.username))} — ${v.yes ? "за" : "против"}`).join(" · ")}</div>` : "";
    return `<div class="card ${!p.closed && !voted ? "open" : ""}">
      <b>${esc(p.question)}</b>
      <div class="small">${esc(p.author)} · ${esc(dayTime(p.createdAt))}${p.closesAt && !p.closed ? ` · до ${esc(dayTime(p.closesAt))}` : ""}${p.closed ? " · закончилось" : ""}</div>
      <div class="small">проголосовали ${p.voted} из ${p.members}${voted ? ` · вы ${p.myVote ? "за" : "против"}` : ""}</div>
      ${result}${voters}
      ${!p.closed ? `<div class="row" style="gap:8px">
        <button class="btn ${p.myVote === true ? "" : "quiet"}" data-vote="${p.id}" data-yes="1">За</button>
        <button class="btn ${p.myVote === false ? "" : "quiet"}" data-vote="${p.id}" data-yes="0">Против</button></div>` : ""}
      ${p.canClose ? `<button class="btn quiet" data-close="${p.id}">Закончить голосование</button>` : ""}
      ${p.note ? `<p class="small">${esc(p.note)}</p>` : ""}
    </div>`;
  };
  app.innerHTML = `
    ${head("Голосования", ctx.group.name, true)}
    ${err ? errorBox(err) : ""}
    ${view.polls.length ? view.polls.map(pollCard).join("") : '<div class="empty">Голосований пока не было.</div>'}
    <h2>Новое голосование</h2>
    <form class="card" id="newPoll">
      <label for="q">Вопрос</label>
      <input id="q" type="text" maxlength="200" required placeholder="Играем в субботу АПЛ?">
      <label><input type="checkbox" id="openVotes"> Открытое: в конце видно, кто как ответил</label>
      <label for="days">Закончится само через, дней (пусто — закончу сам)</label>
      <input id="days" type="text" inputmode="numeric" maxlength="2">
      <button class="btn" type="submit">Начать голосование</button>
    </form>`;
  app.querySelectorAll("[data-vote]").forEach((b) => {
    b.onclick = async () => {
      try { await api("POST", `/groups/${gid}/polls/${b.dataset.vote}/vote`, { yes: b.dataset.yes === "1" }); showPolls(); }
      catch (e) { showPolls(e); }
    };
  });
  app.querySelectorAll("[data-close]").forEach((b) => {
    b.onclick = async () => {
      if (!confirm("Закончить голосование? Голосовать больше будет нельзя.")) return;
      try { await api("POST", `/groups/${gid}/polls/${b.dataset.close}/close`); showPolls(); }
      catch (e) { showPolls(e); }
    };
  });
  document.getElementById("newPoll").onsubmit = async (e) => {
    e.preventDefault();
    const question = document.getElementById("q").value.trim();
    const daysRaw = document.getElementById("days").value.replace(/\D/g, "");
    try {
      await api("POST", `/groups/${gid}/polls`, {
        question, openVotes: document.getElementById("openVotes").checked,
        days: daysRaw ? Number(daysRaw) : null,
      });
      showPolls();
    } catch (er) { showPolls(er); }
  };
}

// --------------------------------------------------------------- чат

async function showChat() {
  spinner();
  const ctx = await currentGroup();
  if (!ctx) return noGroup();
  const gid = ctx.group.id;
  let messages = [];
  let canWrite = true;

  const draw = () => {
    const list = document.getElementById("chatlist");
    const html = messages.length ? messages.map((m) => `
      <div class="msg ${m.mine ? "mine" : ""} ${m.deleted ? "deleted" : ""}">
        <div class="from">${esc(withBadge(m.badge, m.username))} · ${esc(dayTime(m.createdAt))}</div>
        <div class="text">${m.deleted ? "сообщение удалено" : esc(m.text)}</div>
      </div>`).join("") : '<div class="empty">Сообщений пока нет — начните первым.</div>';
    if (list) { list.innerHTML = html; return; }
    app.innerHTML = `
      ${head("Чат", ctx.group.name)}
      <div class="chat" id="chatlist">${html}</div>
      ${canWrite ? `<form class="composer" id="say">
        <textarea id="text" rows="1" maxlength="1000" placeholder="Сообщение" aria-label="Сообщение"></textarea>
        <button class="btn" type="submit">→</button></form>` : ""}`;
    const form = document.getElementById("say");
    if (form) form.onsubmit = async (e) => {
      e.preventDefault();
      const box = document.getElementById("text");
      const text = box.value.trim();
      if (!text) return;
      try {
        const msg = await api("POST", `/groups/${gid}/chat`, { text });
        box.value = "";
        messages.push(msg);
        draw();
        window.scrollTo(0, document.body.scrollHeight);
      } catch (er) { app.insertAdjacentHTML("afterbegin", errorBox(er)); }
    };
  };

  const load = async (initial) => {
    const last = messages.length ? messages[messages.length - 1].id : null;
    const feed = await api("GET", `/groups/${gid}/chat${!initial && last ? `?afterId=${last}` : ""}`);
    canWrite = feed.canWrite !== false;
    const known = new Set(messages.map((m) => m.id));
    const fresh = (feed.messages || []).filter((m) => !known.has(m.id));
    if (initial || fresh.length) {
      messages = initial ? (feed.messages || []) : messages.concat(fresh);
      messages.sort((a, b) => a.id - b.id);
      draw();
      if (messages.length) {
        api("POST", `/groups/${gid}/chat/read`, { lastId: messages[messages.length - 1].id }).catch(() => {});
      }
      return true;
    }
    return false;
  };

  await load(true);
  window.scrollTo(0, document.body.scrollHeight);
  every(5000, async () => {
    try {
      const nearBottom = window.innerHeight + window.scrollY > document.body.scrollHeight - 120;
      if (await load(false) && nearBottom) window.scrollTo(0, document.body.scrollHeight);
    } catch (_) { /* связь вернётся */ }
  });
}

// --------------------------------------------------------------- ещё

async function showMore() {
  spinner();
  const ctx = await currentGroup();
  const groups = ctx ? ctx.groups : [];
  app.innerHTML = `
    ${head("Ещё", store.name)}
    ${groups.length > 1 ? `<h2>Группа</h2>${groups.map((g) => `
      <button class="btn ${g.id === store.group ? "" : "quiet"}" data-group="${g.id}">${esc(g.name)}</button>`).join("")}` : ""}
    <a class="card" href="#/polls"><b>Голосования</b><div class="small">Спросить друзей и ответить на их вопросы</div></a>
    <h2>Оповещения</h2>
    <div class="card" id="pushBox">${pushText(await pushState().catch(() => "unsupported"))}</div>
    <h2>Как на телефоне</h2>
    <div class="card small">На iPhone откройте эту страницу в Safari, нажмите «Поделиться» и
      «На экран „Домой“» — лига откроется как приложение, со своим значком.
      Настройки группы и состав туров пока есть только в приложении для Android.</div>
    <button class="btn quiet" id="out">Выйти</button>`;
  const box = document.getElementById("pushBox");
  box.onclick = async (e) => {
    const action = e.target.dataset.push;
    if (!action) return;
    try {
      if (action === "on") await enablePush(); else await disablePush();
      box.innerHTML = pushText(await pushState());
    } catch (er) { box.insertAdjacentHTML("afterbegin", errorBox(er)); }
  };
  app.querySelectorAll("[data-group]").forEach((b) => {
    b.onclick = () => { store.group = Number(b.dataset.group); location.hash = "#/"; };
  });
  document.getElementById("out").onclick = async () => {
    // сначала отписка — пока вход ещё действует, иначе оповещения шли бы сюда и дальше
    try { await disablePush(); } catch (_) { /* выходим всё равно */ }
    try { await api("POST", "/auth/logout"); } catch (_) { /* выходим всё равно */ }
    signOut();
    route();
  };
}

function pushText(state) {
  switch (state) {
    case "on": return `Оповещения включены: о новых турах, напоминания о прогнозе, итоги, чат.
      <button class="btn quiet" data-push="off">Выключить на этом устройстве</button>`;
    case "off": return `Оповещения выключены. <button class="btn" data-push="on">Включить оповещения</button>`;
    case "denied": return "Оповещения запрещены в настройках браузера. Разрешите их там для этого сайта и вернитесь сюда.";
    case "ios-install": return `На iPhone оповещения приходят только от сайта, добавленного на экран «Домой»:
      «Поделиться» → «На экран „Домой“», затем откройте лигу с этого значка.`;
    default: return "Этот браузер не умеет показывать оповещения от сайтов.";
  }
}

// --------------------------------------------------------------- маршруты

async function route() {
  clearInterval(timer);
  if (!store.token) return showLogin();
  const hash = location.hash.replace(/^#/, "") || "/";
  const tab = hash.startsWith("/table") ? "table" : hash.startsWith("/chat") ? "chat"
    : hash.startsWith("/more") || hash.startsWith("/polls") ? "more" : "rounds";
  tabs.hidden = false;
  tabs.querySelectorAll("a").forEach((a) => a.classList.toggle("on", a.dataset.tab === tab));
  try {
    const round = hash.match(/^\/round\/(\d{4}-\d{2}-\d{2})/);
    if (round) await showRound(round[1]);
    else if (tab === "table") await showTable();
    else if (tab === "chat") await showChat();
    else if (hash.startsWith("/polls")) await showPolls();
    else if (tab === "more") await showMore();
    else await showRounds();
  } catch (e) {
    if (!store.token) return showLogin("Войдите заново.");
    app.innerHTML = `${errorBox(e)}<button class="btn quiet" onclick="location.reload()">Повторить</button>`;
  }
}

window.addEventListener("hashchange", route);
document.addEventListener("visibilitychange", () => {
  // вернулись в приложение после долгого перерыва: перечитываем экран
  if (!document.hidden && store.token && !document.activeElement?.matches("input, textarea")) route();
});
route();

if ("serviceWorker" in navigator) {
  navigator.serviceWorker.register("/sw.js").catch(() => { /* без офлайна тоже работает */ });
  // нажали оповещение, а сайт уже открыт: переходим на нужный экран
  navigator.serviceWorker.addEventListener("message", (e) => {
    if (e.data && e.data.open) location.hash = new URL(e.data.open).hash || "#/";
  });
  // Подписка уже есть: напомним серверу, чей это браузер (после повторного входа — другой участник)
  if (store.token && pushSupported && Notification.permission === "granted") {
    pushSubscription().then((sub) => sub && sendSubscription(sub)).catch(() => {});
  }
}
