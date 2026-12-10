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

async function showTable() {
  spinner();
  const ctx = await currentGroup();
  if (!ctx) return noGroup();
  const rows = await api("GET", `/groups/${ctx.group.id}/leaderboard`);
  app.innerHTML = `
    ${head("Общий зачёт", ctx.group.name)}
    ${rows.length ? `<div class="card standings">${rows.map((r) => `
      <div class="line ${r.leader ? "win" : ""}">
        <div class="place num">${r.place}</div>
        <div class="who"><div class="name">${esc(withBadge(r.badge, r.username))}${r.leader ? " 🟨" : ""}</div>
          <div class="small">туров ${r.rounds} · точных ${r.exactScores} · побед ${r.wins} · шаурм куплено ${r.losses}</div></div>
        <div class="total num">${r.totalPoints}</div>
      </div>`).join("")}</div>`
    : '<div class="empty">Общий зачёт появится после первого завершённого тура.</div>'}`;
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
    <h2>Оповещения</h2>
    <div class="card" id="pushBox">${pushText(await pushState().catch(() => "unsupported"))}</div>
    <h2>Как на телефоне</h2>
    <div class="card small">На iPhone откройте эту страницу в Safari, нажмите «Поделиться» и
      «На экран „Домой“» — лига откроется как приложение, со своим значком.
      Настройки группы, состав туров, история и голосования пока есть только в приложении
      для Android.</div>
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
    : hash.startsWith("/more") ? "more" : "rounds";
  tabs.hidden = false;
  tabs.querySelectorAll("a").forEach((a) => a.classList.toggle("on", a.dataset.tab === tab));
  try {
    const round = hash.match(/^\/round\/(\d{4}-\d{2}-\d{2})/);
    if (round) await showRound(round[1]);
    else if (tab === "table") await showTable();
    else if (tab === "chat") await showChat();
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
