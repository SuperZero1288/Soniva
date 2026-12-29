(() => {
  'use strict';

  const REPO = 'SuperZero1288/Soniva';
  const RELEASES_PAGE = `https://github.com/${REPO}/releases`;
  const API_URL = `https://api.github.com/repos/${REPO}/releases?per_page=15`;
  const FORM_TAG_RE = /^FORM-(?:\d{2}|[1-9]\d{2,})\.(?:\d{2}|[1-9]\d{2,})\.(?:\d{3}|[1-9]\d{3,})(?:-(dev|alpha|beta|rc)\.([1-9]\d*))?$/;
  const CHANNEL_LABEL = { dev: '開発版', alpha: 'アルファ版', beta: 'ベータ版', rc: 'RC 版' };
  const REDUCED_MOTION = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  const THEME_CAPTIONS = {
    material: 'Material — Material 3 Expressive ベースのトーナル設計',
    solid: 'Solid — HIG 準拠のフルブリード＆高コントラスト設計',
    graphite: 'Graphite — 彩度を抑えたモノクローム＆ Geist 設計',
    everything: 'Everything — ドットマトリクス＆ハードウェア調 UI',
  };
  const THEME_META_COLOR = {
    material: '#131218',
    solid: '#000000',
    graphite: '#0B0B0C',
    everything: '#000000',
  };

  // Exact 9 AppIconStyle.ALL colorways from app/src/main/java/app/soniva/App.kt
  const ICON_VARIANTS = [
    { name: 'バイオレット', bg: '#381E72', flower: '#D0BCFF', play: '#381E72' },
    { name: 'オーシャン', bg: '#0B305B', flower: '#A8C8FF', play: '#0B305B' },
    { name: 'エメラルド', bg: '#083D2E', flower: '#89F8C7', play: '#083D2E' },
    { name: 'サンセット', bg: '#5C2308', flower: '#FFB596', play: '#5C2308' },
    { name: 'サクラ', bg: '#5A1636', flower: '#FFB0CE', play: '#5A1636' },
    { name: 'クリムゾン', bg: '#5E1119', flower: '#FFB3B6', play: '#5E1119' },
    { name: 'アンバー', bg: '#473100', flower: '#FFDF92', play: '#473100' },
    { name: 'オニキス', bg: '#121215', flower: '#F2F2F6', play: '#D71921' },
    { name: 'フロスト', bg: '#F0F1F6', flower: '#1E1E24', play: '#F0F1F6' },
  ];

  const SCALLOP_D = 'M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z';
  const PLAY_D = 'M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z';

  // ---------- 1. Site-wide 4-theme switcher ----------
  const root = document.documentElement;
  const metaTheme = document.querySelector('meta[name="theme-color"]');
  const themeButtons = document.querySelectorAll('[data-theme-pick]');
  const themeCaption = document.getElementById('themeCaption');

  function applyTheme(name) {
    if (!THEME_CAPTIONS[name]) return;
    root.dataset.theme = name;
    if (metaTheme) metaTheme.setAttribute('content', THEME_META_COLOR[name]);
    if (themeCaption) themeCaption.textContent = THEME_CAPTIONS[name];
    themeButtons.forEach((btn) => {
      const active = btn.dataset.themePick === name;
      btn.classList.toggle('is-active', active);
      if (btn.getAttribute('role') === 'tab') {
        btn.setAttribute('aria-selected', String(active));
      }
    });
  }

  themeButtons.forEach((btn) => {
    btn.addEventListener('click', () => applyTheme(btn.dataset.themePick));
  });

  // ---------- 2. Hero interactive player & spectrum bars ----------
  const specWrap = document.getElementById('specBars');
  const specCount = 24;
  const specBars = [];
  if (specWrap) {
    for (let i = 0; i < specCount; i++) {
      const b = document.createElement('span');
      b.className = 'spec-bar';
      b.style.height = `${16 + Math.round(Math.sin(i * 0.45) * 10 + 12)}%`;
      specWrap.appendChild(b);
      specBars.push(b);
    }
  }

  const demoPlay = document.getElementById('demoPlay');
  const demoPrev = document.getElementById('demoPrev');
  const demoNext = document.getElementById('demoNext');
  const demoProgress = document.getElementById('demoProgress');
  const demoElapsed = document.getElementById('demoElapsed');
  const demoBpm = document.getElementById('demoBpm');

  const DEMO_TRACKS = [
    { title: 'Midnight Resonance', artist: 'Soniva Session', bpm: 128, dur: 224 },
    { title: 'Parallel Signal', artist: 'SoundCloud Mix', bpm: 142, dur: 198 },
    { title: 'Quiet Drift', artist: 'Local FLAC Archive', bpm: 96, dur: 256 },
  ];
  let trackIdx = 0;
  let playing = true;
  let elapsedSec = 94;
  let tickPhase = 0;

  function fmtTime(sec) {
    const m = Math.floor(sec / 60);
    const s = Math.floor(sec % 60);
    return `${m}:${String(s).padStart(2, '0')}`;
  }

  function renderTrack() {
    const t = DEMO_TRACKS[trackIdx];
    const titleEl = document.querySelector('.dev-title');
    const artistEl = document.querySelector('.dev-artist');
    const times = document.querySelectorAll('.dev-seek-times span');
    if (titleEl) titleEl.textContent = t.title;
    if (artistEl) artistEl.textContent = t.artist;
    if (demoBpm) demoBpm.textContent = `${t.bpm} BPM`;
    if (times[1]) times[1].textContent = fmtTime(t.dur);
    if (demoElapsed) demoElapsed.textContent = fmtTime(elapsedSec);
    if (demoProgress) demoProgress.style.width = `${Math.min(100, (elapsedSec / t.dur) * 100).toFixed(1)}%`;
  }

  if (demoPlay) {
    demoPlay.addEventListener('click', () => {
      playing = !playing;
      demoPlay.setAttribute('aria-pressed', String(playing));
      if (!playing) {
        specBars.forEach((b) => { b.style.height = '8%'; });
      }
    });
  }
  if (demoPrev) {
    demoPrev.addEventListener('click', () => {
      trackIdx = (trackIdx + DEMO_TRACKS.length - 1) % DEMO_TRACKS.length;
      elapsedSec = 24;
      renderTrack();
    });
  }
  if (demoNext) {
    demoNext.addEventListener('click', () => {
      trackIdx = (trackIdx + 1) % DEMO_TRACKS.length;
      elapsedSec = 18;
      renderTrack();
    });
  }

  if (!REDUCED_MOTION) {
    window.setInterval(() => {
      if (!playing || document.hidden) return;
      tickPhase += 0.35;
      const t = DEMO_TRACKS[trackIdx];
      elapsedSec = (elapsedSec + 0.25) % t.dur;
      if (demoElapsed) demoElapsed.textContent = fmtTime(elapsedSec);
      if (demoProgress) demoProgress.style.width = `${((elapsedSec / t.dur) * 100).toFixed(1)}%`;
      for (let i = 0; i < specBars.length; i++) {
        const wave = Math.sin(tickPhase * 1.4 + i * 0.55) * 0.5 + 0.5;
        const bassWeight = 1 - (i / specBars.length) * 0.45;
        const h = Math.round(12 + wave * bassWeight * 68);
        specBars[i].style.height = `${h}%`;
      }
    }, 250);
  }

  // ---------- 3. 9 App Icon Colorways ----------
  const swatchHost = document.getElementById('iconSwatches');
  const iconNameEl = document.getElementById('iconName');
  const headerLogoBg = document.querySelector('.hd .logo-bg');
  const headerLogoFlower = document.querySelector('.hd .logo-flower');
  const headerLogoPlay = document.querySelector('.hd .logo-play');

  if (swatchHost) {
    ICON_VARIANTS.forEach((v, idx) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'icon-swatch' + (idx === 0 ? ' is-active' : '');
      btn.setAttribute('role', 'radio');
      btn.setAttribute('aria-checked', String(idx === 0));
      btn.setAttribute('aria-label', v.name);
      btn.title = v.name;
      btn.innerHTML = `<svg viewBox="0 0 108 108" aria-hidden="true"><rect width="108" height="108" rx="24" fill="${v.bg}"/><path fill="${v.flower}" d="${SCALLOP_D}"/><path fill="${v.play}" d="${PLAY_D}"/></svg>`;
      btn.addEventListener('click', () => {
        swatchHost.querySelectorAll('.icon-swatch').forEach((el, j) => {
          el.classList.toggle('is-active', j === idx);
          el.setAttribute('aria-checked', String(j === idx));
        });
        if (iconNameEl) iconNameEl.textContent = v.name;
        if (headerLogoBg) headerLogoBg.setAttribute('fill', v.bg);
        if (headerLogoFlower) headerLogoFlower.setAttribute('fill', v.flower);
        if (headerLogoPlay) headerLogoPlay.setAttribute('fill', v.play);
      });
      swatchHost.appendChild(btn);
    });
  }

  // ---------- 4. Record Widget & Tab Bar Interactive Demos ----------
  const recWidget = document.getElementById('recordWidget');
  const recBgBtn = document.getElementById('recBgBtn');
  const recShapeBtn = document.getElementById('recShapeBtn');
  const recNeedleBtn = document.getElementById('recNeedleBtn');
  const recStateLabel = document.getElementById('recStateLabel');
  let recBg = true;
  let recChip = false;
  let recNeedle = true;

  function syncRecordWidget() {
    if (!recWidget) return;
    recWidget.classList.toggle('has-bg', recBg);
    recWidget.classList.toggle('is-card', !recChip);
    recWidget.classList.toggle('is-chip', recChip);
    recWidget.classList.toggle('has-needle', recBg && recNeedle);
    if (recBgBtn) {
      recBgBtn.classList.toggle('is-on', recBg);
      recBgBtn.setAttribute('aria-pressed', String(recBg));
      recBgBtn.textContent = recBg ? '背景 ON' : '背景 OFF';
    }
    if (recShapeBtn) {
      recShapeBtn.disabled = !recBg;
      recShapeBtn.classList.toggle('is-on', recBg && recChip);
      recShapeBtn.setAttribute('aria-pressed', String(recChip));
      recShapeBtn.textContent = recChip ? 'チップ' : 'カード';
    }
    if (recNeedleBtn) {
      recNeedleBtn.disabled = !recBg;
      recNeedleBtn.classList.toggle('is-on', recBg && recNeedle);
      recNeedleBtn.setAttribute('aria-pressed', String(recNeedle));
      recNeedleBtn.textContent = recNeedle ? '針を表示 ON' : '針を表示 OFF';
    }
    if (recStateLabel) {
      recStateLabel.textContent = !recBg
        ? '背景なし · 盤面のみ'
        : `背景あり · ${recChip ? 'チップ' : 'カード'} · ${recNeedle ? '針あり' : '針なし'}`;
    }
  }

  recBgBtn?.addEventListener('click', () => { recBg = !recBg; syncRecordWidget(); });
  recShapeBtn?.addEventListener('click', () => { if (recBg) { recChip = !recChip; syncRecordWidget(); } });
  recNeedleBtn?.addEventListener('click', () => { if (recBg) { recNeedle = !recNeedle; syncRecordWidget(); } });
  syncRecordWidget();

  const tabDemo = document.getElementById('tabDemo');
  const tabDefBtn = document.getElementById('tabDefBtn');
  const tabFloatBtn = document.getElementById('tabFloatBtn');
  function setTabDemo(floating) {
    tabDemo?.classList.toggle('is-floating', floating);
    tabDefBtn?.classList.toggle('is-active', !floating);
    tabDefBtn?.setAttribute('aria-selected', String(!floating));
    tabFloatBtn?.classList.toggle('is-active', floating);
    tabFloatBtn?.setAttribute('aria-selected', String(floating));
  }
  tabDefBtn?.addEventListener('click', () => setTabDemo(false));
  tabFloatBtn?.addEventListener('click', () => setTabDemo(true));

  // ---------- 5. 10-Band EQ & DSEE Interactive Demo ----------
  const EQ_FREQS = ['31', '62', '125', '250', '500', '1K', '2K', '4K', '8K', '16K'];
  const EQ_PRESETS = {
    flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
    bass: [5, 4, 3, 1, 0, 0, 0, 1, 1, 0],
    vocal: [-1, -1, 0, 1, 3, 4, 3, 1, 0, -1],
    clear: [1, 0, -1, 0, 1, 2, 3, 4, 3, 2],
  };
  const eqHost = document.getElementById('eqBands');
  const eqPresetBtns = document.querySelectorAll('[data-eq]');
  const eqInputs = [];
  const eqDbLabels = [];

  function fmtDb(val) {
    const n = Number(val);
    return n > 0 ? `+${n}` : `${n}`;
  }

  function setEqValues(arr) {
    arr.forEach((v, idx) => {
      if (eqInputs[idx]) eqInputs[idx].value = String(v);
      if (eqDbLabels[idx]) {
        eqDbLabels[idx].textContent = fmtDb(v);
        eqDbLabels[idx].classList.toggle('is-zero', Number(v) === 0);
      }
    });
  }

  if (eqHost) {
    EQ_FREQS.forEach((freq, idx) => {
      const col = document.createElement('div');
      col.className = 'eq-col';

      const wrap = document.createElement('div');
      wrap.className = 'eq-track-wrap';
      const zero = document.createElement('span');
      zero.className = 'eq-zero-line';
      const input = document.createElement('input');
      input.type = 'range';
      input.min = '-12';
      input.max = '12';
      input.step = '1';
      input.value = '0';
      input.className = 'eq-slider';
      input.setAttribute('aria-label', `${freq} Hz ゲイン (dB)`);
      wrap.append(zero, input);

      const fLbl = document.createElement('span');
      fLbl.className = 'eq-freq mono';
      fLbl.textContent = freq;

      const dLbl = document.createElement('span');
      dLbl.className = 'eq-db mono is-zero';
      dLbl.textContent = '0';

      input.addEventListener('input', () => {
        const n = Number(input.value);
        dLbl.textContent = fmtDb(n);
        dLbl.classList.toggle('is-zero', n === 0);
        eqPresetBtns.forEach((b) => { b.classList.remove('is-active'); b.setAttribute('aria-selected', 'false'); });
      });

      eqInputs.push(input);
      eqDbLabels.push(dLbl);
      col.append(wrap, fLbl, dLbl);
      eqHost.appendChild(col);
    });
  }

  eqPresetBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const key = btn.dataset.eq;
      if (!EQ_PRESETS[key]) return;
      eqPresetBtns.forEach((b) => {
        const on = b === btn;
        b.classList.toggle('is-active', on);
        b.setAttribute('aria-selected', String(on));
      });
      setEqValues(EQ_PRESETS[key]);
    });
  });

  const dseeBtn = document.getElementById('dseeBtn');
  const DSEE_MODES = ['OFF', 'Natural', 'Clear', 'Dynamic'];
  let dseeIdx = 1;
  dseeBtn?.addEventListener('click', () => {
    dseeIdx = (dseeIdx + 1) % DSEE_MODES.length;
    const mode = DSEE_MODES[dseeIdx];
    dseeBtn.textContent = mode;
    dseeBtn.classList.toggle('is-on', dseeIdx > 0);
    dseeBtn.setAttribute('aria-pressed', String(dseeIdx > 0));
  });

  // ---------- 6. Copy SHA-256 ----------
  const copyBtn = document.getElementById('copyShaBtn');
  const shaVal = document.getElementById('shaVal');
  copyBtn?.addEventListener('click', async () => {
    const text = shaVal?.textContent?.trim();
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      copyBtn.textContent = 'コピーしました';
      window.setTimeout(() => { copyBtn.textContent = 'コピー'; }, 1600);
    } catch (_) {
      copyBtn.textContent = '手動で選択';
      window.setTimeout(() => { copyBtn.textContent = 'コピー'; }, 1600);
    }
  });

  // ---------- 7. Live GitHub Releases Integration (FORM 1.0 + Safe Markdown Renderer) ----------
  function splitFormTag(tag) {
    const m = FORM_TAG_RE.exec(tag);
    if (!m) return { base: tag, compactBase: tag, chip: null, channel: null };
    const rawBody = tag.replace(/^FORM-/, '');
    const dash = rawBody.indexOf('-');
    const core = dash >= 0 ? rawBody.slice(0, dash) : rawBody;
    const chip = m[1] ? `${m[1].toUpperCase()} ${m[2]}` : null;
    return { base: `FORM ${core}`, compactBase: core, chip, channel: m[1] || null };
  }

  function extractShaFromBody(body) {
    if (typeof body !== 'string') return null;
    const m = body.match(/\b([a-f0-9]{64})\b/i);
    return m ? m[1].toLowerCase() : null;
  }

  function appendInlineNodes(parent, text) {
    // Safe DOM construction (zero innerHTML from remote Markdown!)
    let i = 0;
    const n = text.length;
    let buf = '';
    function flush() {
      if (buf) { parent.appendChild(document.createTextNode(buf)); buf = ''; }
    }
    while (i < n) {
      const ch = text[i];
      if (ch === '`') {
        const end = text.indexOf('`', i + 1);
        if (end > i + 1) {
          flush();
          const code = document.createElement('code');
          code.textContent = text.slice(i + 1, end);
          parent.appendChild(code);
          i = end + 1;
          continue;
        }
      }
      if (ch === '[') {
        const cb = text.indexOf(']', i + 1);
        if (cb > i + 1 && text[cb + 1] === '(') {
          const cp = text.indexOf(')', cb + 2);
          if (cp > cb + 2) {
            const label = text.slice(i + 1, cb);
            const url = text.slice(cb + 2, cp).trim();
            if (/^https?:\/\//.test(url)) {
              flush();
              const a = document.createElement('a');
              a.href = url;
              a.target = '_blank';
              a.rel = 'noopener noreferrer';
              a.textContent = label;
              parent.appendChild(a);
              i = cp + 1;
              continue;
            }
          }
        }
      }
      if (ch === '*' && text[i + 1] === '*') {
        const end = text.indexOf('**', i + 2);
        if (end > i + 2) {
          flush();
          const strong = document.createElement('strong');
          appendInlineNodes(strong, text.slice(i + 2, end));
          parent.appendChild(strong);
          i = end + 2;
          continue;
        }
      }
      buf += ch;
      i++;
    }
    flush();
  }

  function renderReleaseNotes(container, rawBody) {
    if (!container || typeof rawBody !== 'string') return;
    const cleaned = rawBody
      .replace(/\r\n/g, '\n')
      .replace(/<details[\s\S]*?<\/details>/gi, '')
      .replace(/<\/?[a-z][^>]*>/gi, '')
      .trim();
    if (!cleaned) return;
    const frag = document.createDocumentFragment();
    let listEl = null;
    let listTag = null;

    function closeList() {
      if (listEl) { frag.appendChild(listEl); listEl = null; listTag = null; }
    }

    const lines = cleaned.split('\n');
    let rendered = 0;
    for (const line of lines) {
      if (rendered >= 26) break;
      const t = line.trim();
      if (!t || /^-{3,}$/.test(t)) { closeList(); continue; }
      const hm = /^#{1,3}\s+(.+)$/.exec(t);
      if (hm) {
        closeList();
        const h4 = document.createElement('h4');
        appendInlineNodes(h4, hm[1].trim());
        frag.appendChild(h4);
        rendered++;
        continue;
      }
      const bm = /^(\s*)[-*•]\s+(.+)$/.exec(line);
      if (bm) {
        if (listTag !== 'ul') { closeList(); listEl = document.createElement('ul'); listTag = 'ul'; }
        const li = document.createElement('li');
        if (bm[1].length >= 2) li.className = 'sub-li';
        appendInlineNodes(li, bm[2].trim());
        listEl.appendChild(li);
        rendered++;
        continue;
      }
      const nm = /^(\d{1,2})\.\s+(.+)$/.exec(t);
      if (nm) {
        if (listTag !== 'ol') { closeList(); listEl = document.createElement('ol'); listTag = 'ol'; }
        const li = document.createElement('li');
        appendInlineNodes(li, nm[2].trim());
        listEl.appendChild(li);
        rendered++;
        continue;
      }
      closeList();
      const p = document.createElement('p');
      appendInlineNodes(p, t);
      frag.appendChild(p);
      rendered++;
    }
    closeList();
    if (frag.childNodes.length > 0) {
      container.replaceChildren(frag);
    }
  }

  function pickLatestRelease(items) {
    let newest = null;
    for (const item of items) {
      if (!item || item.draft !== false || !Array.isArray(item.assets)) continue;
      const tag = item.tag_name;
      const match = typeof tag === 'string' && FORM_TAG_RE.exec(tag);
      if (!match || Boolean(match[1]) !== Boolean(item.prerelease)) continue;
      const published = Date.parse(item.published_at);
      if (!Number.isFinite(published) || (newest && published <= newest.published)) continue;
      const expectedName = `Soniva-${tag}.apk`;
      const expectedUrl = `${RELEASES_PAGE}/download/${tag}/${expectedName}`;
      const apk = item.assets.find(
        (a) => a && a.name === expectedName && a.state === 'uploaded' && a.size > 0 && a.browser_download_url === expectedUrl
      );
      if (!apk) continue;
      const digest = typeof apk.digest === 'string' && apk.digest.startsWith('sha256:')
        ? apk.digest.slice(7).toLowerCase()
        : extractShaFromBody(item.body);
      newest = {
        tag,
        published,
        dateStr: String(item.published_at || '').slice(0, 10),
        url: apk.browser_download_url,
        name: apk.name,
        sizeMb: (apk.size / (1024 * 1024)).toFixed(1),
        channel: match[1] || null,
        notes: item.body || '',
        sha256: digest,
      };
    }
    return newest;
  }

  function applyRelease(rel) {
    if (!rel) return;
    const parts = splitFormTag(rel.tag);
    const fullVer = rel.tag.replace(/^FORM-/, 'FORM ');
    const tagUrl = `${RELEASES_PAGE}/tag/${rel.tag}`;

    const setText = (id, v) => { const el = document.getElementById(id); if (el) el.textContent = v; };
    const setChip = (id) => {
      const el = document.getElementById(id);
      if (!el) return;
      if (parts.chip) { el.textContent = parts.chip; el.hidden = false; }
      else { el.hidden = true; }
    };

    setText('navVerBase', parts.compactBase);
    setChip('navVerChip');
    setText('heroVerBase', parts.base);
    setChip('heroVerChip');
    setText('dlVerBase', parts.base);
    setChip('dlVerChip');
    setText('specVersion', fullVer);
    setText('heroSize', `${rel.sizeMb} MB`);
    setText('dlMeta', `${rel.dateStr || '公開中'} · ${rel.sizeMb} MB · Android 4.0+`);

    const heroDl = document.getElementById('heroDownload');
    if (heroDl) heroDl.href = rel.url;
    setText('heroDownloadText', `${CHANNEL_LABEL[rel.channel] || '最新'} APK をダウンロード`);

    const dlBtn = document.getElementById('dlButton');
    if (dlBtn) dlBtn.href = rel.url;
    setText('dlButtonText', `${CHANNEL_LABEL[rel.channel] || '最新'} APK をダウンロード`);
    setText('shaFileLabel', `SHA-256 · ${rel.name}`);

    const heroNotes = document.getElementById('heroNotes');
    if (heroNotes) heroNotes.href = tagUrl;
    const notesLink = document.getElementById('notesLink');
    if (notesLink) notesLink.href = tagUrl;

    if (rel.sha256 && shaVal) shaVal.textContent = rel.sha256;
    if (rel.notes) renderReleaseNotes(document.getElementById('releaseNotesBody'), rel.notes);
  }

  fetch(API_URL, { headers: { Accept: 'application/vnd.github+json' } })
    .then((r) => (r.ok ? r.json() : Promise.reject(new Error(`HTTP ${r.status}`))))
    .then((items) => {
      if (Array.isArray(items)) applyRelease(pickLatestRelease(items));
    })
    .catch(() => {
      // Static fallback links & checksum remain intact when offline or rate-limited
    });
})();
