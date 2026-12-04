const $ = id => document.getElementById(id);
const selected = {clubId: '', competitionId: '', teamId: '', gender: 'm'};
let authMode = 'login';

function showAuth(message = '') {
  $('app').hidden = true;
  $('account-menu').hidden = true;
  $('auth-screen').hidden = false;
  $('account-email').textContent = '';
  $('overview').replaceChildren();
  $('swimmers').replaceChildren();
  $('schedule').replaceChildren();
  fillSelect($('club'), [], 'Verein wählen', '');
  fillSelect($('competition'), [], 'Wettkampf wählen', '');
  fillSelect($('team'), [], 'Keine Aufstellung gewählt', '');
  $('auth-notice').textContent = message;
  $('auth-notice').hidden = !message;
}

async function showApp(profile) {
  selected.clubId = ''; selected.competitionId = ''; selected.teamId = '';
  notice('');
  await refresh();
  $('auth-screen').hidden = true;
  $('app').hidden = false;
  $('account-menu').hidden = false;
  $('account-email').textContent = profile.email;
  $('google-option').hidden = !profile.googleEnabled;
  $('google-link').hidden = !profile.googleEnabled || profile.hasGoogle;
}

function setAuthMode(mode) {
  authMode = mode;
  $('login-tab').classList.toggle('active', mode === 'login');
  $('register-tab').classList.toggle('active', mode === 'register');
  $('auth-submit').textContent = mode === 'login' ? 'Anmelden' : 'Konto erstellen';
  $('auth-password').autocomplete = mode === 'login' ? 'current-password' : 'new-password';
  $('auth-password').minLength = mode === 'login' ? 0 : 12;
  $('password-help').hidden = mode === 'login';
  $('auth-notice').hidden = true;
}

$('login-tab').addEventListener('click', () => setAuthMode('login'));
$('register-tab').addEventListener('click', () => setAuthMode('register'));
$('auth-form').addEventListener('submit', async event => {
  event.preventDefault();
  const button = $('auth-submit'); button.disabled = true;
  try {
    await postForm('/api/auth/' + authMode, {email: $('auth-email').value, password: $('auth-password').value});
    $('auth-password').value = '';
    await showApp(await api('/api/auth/me'));
  } catch (error) { showAuth(error.message); }
  finally { button.disabled = false; }
});
$('logout').addEventListener('click', async () => {
  try { await postForm('/api/auth/logout', {}); showAuth(); }
  catch (error) { notice(error.message, true); }
});

function notice(message, error = false) {
  const box = $('notice');
  box.textContent = message;
  box.classList.toggle('error', error);
  box.hidden = !message;
}

async function api(url, options = {}) {
  const response = await fetch(url, {cache: 'no-store', ...options});
  const data = await response.json();
  if (response.status === 401 && !url.startsWith('/api/auth/')) showAuth('Deine Sitzung ist abgelaufen. Bitte melde dich erneut an.');
  if (!response.ok) throw new Error(data.error || 'Anfrage fehlgeschlagen.');
  return data;
}

function fillSelect(element, items, placeholder, current) {
  element.replaceChildren(new Option(placeholder, ''));
  for (const item of items) element.add(new Option(item.name, String(item.id)));
  if (items.some(item => String(item.id) === current)) element.value = current;
  else element.value = '';
  return element.value;
}

function renderOverview(items) {
  const root = $('overview'); root.replaceChildren();
  for (const tournament of items) {
    const card = document.createElement('div'); card.className = 'overview-item';
    const heading = document.createElement('h3'); heading.textContent = tournament.name; card.append(heading);
    if (!tournament.teams.length) {
      const empty = document.createElement('p'); empty.textContent = 'Noch keine Aufstellung'; card.append(empty);
    }
    for (const team of tournament.teams) {
      const button = document.createElement('button'); button.type = 'button'; button.className = 'overview-team';
      const name = document.createElement('span'); name.textContent = `${team.club} · ${team.name}`;
      const count = document.createElement('small'); count.textContent = `${team.starts} Starts`;
      button.append(name, count);
      button.addEventListener('click', async () => {
        selected.clubId = String(team.clubId); selected.competitionId = String(tournament.id);
        selected.teamId = String(team.id); selected.gender = team.gender;
        document.querySelector(`input[name=gender][value=${team.gender}]`).checked = true;
        try { await refresh(); $('schedule').scrollIntoView({behavior: 'smooth'}); }
        catch (error) { notice(error.message, true); }
      });
      card.append(button);
    }
    root.append(card);
  }
}

function renderSchedule(view) {
  const root = $('schedule');
  root.replaceChildren();
  $('points').textContent = view.points == null ? '– Punkte' : `${view.points.toLocaleString('de-DE')} Punkte`;
  if (!view.runs.length) {
    root.className = 'schedule empty';
    root.textContent = 'Wähle einen Verein und einen Wettkampf, um den Ablauf zu sehen.';
    return;
  }
  root.className = 'schedule schedule-grid';
  for (const section of view.sections) {
    const list = document.createElement('div'); list.className = 'section-list';
    const heading = document.createElement('h3'); heading.textContent = `Abschnitt ${section}`; list.append(heading);
    for (const run of view.runs.filter(run => run.section === section)) {
      const row = document.createElement('div'); row.className = 'run';
      const number = document.createElement('strong'); number.textContent = `WK ${run.number}`;
      const event = document.createElement('span'); event.textContent = run.event;
      const assignment = document.createElement('span'); assignment.textContent = run.assignment;
      if (run.assignment !== '–') assignment.className = 'assigned';
      row.append(number, event, assignment); list.append(row);
    }
    root.append(list);
  }
}

async function refresh() {
  const query = new URLSearchParams(selected);
  const data = await api('/api/state?' + query);
  renderOverview(data.overview);
  selected.clubId = fillSelect($('club'), data.clubs, 'Verein wählen', selected.clubId);
  selected.competitionId = fillSelect($('competition'), data.competitions, 'Wettkampf wählen', selected.competitionId);
  selected.teamId = fillSelect($('team'), data.teams, 'Keine Aufstellung gewählt', selected.teamId);
  $('club-summary').textContent = data.swimmers.length;
  $('team-count').textContent = data.teams.length;
  const list = $('swimmers'); list.replaceChildren();
  for (const swimmer of data.swimmers) {
    const row = document.createElement('div'); row.className = 'swimmer';
    const name = document.createElement('span'); name.textContent = swimmer.name;
    const gender = document.createElement('span'); gender.textContent = swimmer.gender === 'm' ? 'M' : 'W';
    row.append(name, gender); list.append(row);
  }
  $('delete-team').disabled = !selected.teamId;
  $('export').classList.toggle('disabled', !selected.teamId);
  $('export').setAttribute('aria-disabled', String(!selected.teamId));
  $('export').href = selected.teamId ? '/api/teams/export?' + new URLSearchParams({teamId: selected.teamId, gender: selected.gender}) : '#';
  renderSchedule(data.view);
}

async function submit(form, action) {
  const button = form.querySelector('button[type=submit]');
  button.disabled = true;
  notice('');
  try { await action(); await refresh(); }
  catch (error) { notice(error.message, true); }
  finally { button.disabled = false; }
}

function postForm(url, values) {
  return api(url, {method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: new URLSearchParams(values)});
}

function upload(url, file) {
  if (!file) throw new Error('Bitte eine Datei auswählen.');
  if (file.size > 10 * 1024 * 1024) throw new Error('Die Datei darf höchstens 10 MB groß sein.');
  return api(url, {method: 'POST', headers: {'Content-Type': 'application/octet-stream'}, body: file});
}

$('club').addEventListener('change', async event => {
  selected.clubId = event.target.value; selected.teamId = '';
  try { await refresh(); } catch (error) { notice(error.message, true); }
});
$('competition').addEventListener('change', async event => {
  selected.competitionId = event.target.value; selected.teamId = '';
  try { await refresh(); } catch (error) { notice(error.message, true); }
});
$('team').addEventListener('change', async event => {
  selected.teamId = event.target.value;
  try { await refresh(); } catch (error) { notice(error.message, true); }
});
document.querySelectorAll('input[name=gender]').forEach(input => input.addEventListener('change', async event => {
  selected.gender = event.target.value;
  try { await refresh(); } catch (error) { notice(error.message, true); }
}));

$('club-form').addEventListener('submit', event => {event.preventDefault(); submit(event.target, async () => {
  const result = await postForm('/api/clubs', {name: event.target.elements.name.value});
  selected.clubId = String(result.id); selected.teamId = '';
  event.target.reset(); notice(result.message);
});});
$('swimmer-form').addEventListener('submit', event => {event.preventDefault(); submit(event.target, async () => {
  if (!selected.clubId) throw new Error('Bitte zuerst einen Verein wählen.');
  const result = await upload('/api/swimmers/import?clubId=' + encodeURIComponent(selected.clubId), event.target.elements.file.files[0]);
  event.target.reset(); notice(result.message);
});});
$('competition-form').addEventListener('submit', event => {event.preventDefault(); submit(event.target, async () => {
  const file = event.target.elements.file.files[0];
  if (!file) throw new Error('Bitte eine Datei auswählen.');
  const name = file.name.replace(/\.[^.]+$/, '');
  const result = await upload('/api/competitions/import?name=' + encodeURIComponent(name), file);
  event.target.reset(); notice(result.message);
});});
$('optimize-form').addEventListener('submit', event => {event.preventDefault(); submit(event.target, async () => {
  if (!selected.clubId || !selected.competitionId) throw new Error('Bitte Verein und Wettkampf wählen.');
  const button = $('optimize'); button.textContent = 'Berechnung läuft …';
  try {
    const result = await postForm('/api/teams/optimize', {clubId: selected.clubId, competitionId: selected.competitionId,
      gender: selected.gender, pauseGap: $('gap').value});
    notice(result.message);
    selected.teamId = String(result.teamId);
  } finally { button.textContent = 'Aufstellung berechnen ↗'; }
});});
$('delete-team').addEventListener('click', async () => {
  if (!selected.teamId || !confirm('Diese Aufstellung und ihre Starts wirklich löschen?')) return;
  const button = $('delete-team'); button.disabled = true;
  try {
    const result = await postForm('/api/teams/delete', {teamId: selected.teamId});
    selected.teamId = ''; await refresh(); notice(result.message);
  } catch (error) { notice(error.message, true); button.disabled = false; }
});

const authError = new URLSearchParams(location.search).get('authError');
if (authError) history.replaceState(null, '', '/');
api('/api/auth/me').then(showApp).catch(async () => {
  showAuth(authError || '');
  try { const config = await api('/api/auth/config'); $('google-option').hidden = !config.googleEnabled; }
  catch (_) { $('google-option').hidden = true; }
});
