(() => {
  'use strict';

  const REPO = 'SuperZero1288/Soniva';
  const RELEASES_URL = `https://github.com/${REPO}/releases`;
  const FORM_V2_RE = /^FORM-(?:\d{2}|[1-9]\d{2,})\.(beta|rl)\.(?:0|[1-9]\d*)(?:-[1-9]\d*)?$/;
  const FORM_V1_RE = /^FORM-(?:\d{2}|[1-9]\d{2,})\.(?:\d{2}|[1-9]\d{2,})\.(?:\d{3}|[1-9]\d{3,})(?:-(dev|alpha|beta|rc)\.[1-9]\d*)?$/;
  const CH_LABEL = { stable: '正式版', rc: 'RC', beta: 'ベータ版', alpha: 'アルファ版', dev: '開発版' };

  function parseFormChannel(tag) {
    if (typeof tag !== 'string') return null;
    const m2 = FORM_V2_RE.exec(tag);
    if (m2) return m2[1] === 'rl' ? 'stable' : m2[1];
    const m1 = FORM_V1_RE.exec(tag);
    if (m1) return m1[1] || 'stable';
    return null;
  }
  const REDUCED_MOTION = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  const FALLBACK_RELEASES = [
    {
      tag: 'FORM-00.beta.6',
      name: 'Soniva — FORM 00.beta.6',
      channel: 'beta',
      publishedAt: '2027-01-02T13:37:00Z',
      apkName: 'Soniva-FORM-00.beta.6.apk',
      apkUrl: 'https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.beta.6/Soniva-FORM-00.beta.6.apk',
      size: 8670817,
      htmlUrl: 'https://github.com/SuperZero1288/Soniva/releases/tag/FORM-00.beta.6',
      sha256: 'c07139be2d2a98ca61ce5ae79d2cc9fda0ad4aa6ea571bdc48d5252214e264aa',
      notes: '新 FORM バージョン体系（FORM 00.beta.6）への移行、プレミアム限定楽曲の鍵アイコン表示と下部通知、再生画面の長い作曲者名スクロールとタップ追従に対応した公開ベータ版です。',
    },
    {
      tag: 'FORM-00.02.000-beta.1',
      name: 'Soniva — FORM 00.02.000-beta.1',
      channel: 'beta',
      publishedAt: '2026-12-29T03:34:34Z',
      apkName: 'Soniva-FORM-00.02.000-beta.1.apk',
      apkUrl: 'https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.02.000-beta.1/Soniva-FORM-00.02.000-beta.1.apk',
      size: 8624540,
      htmlUrl: 'https://github.com/SuperZero1288/Soniva/releases/tag/FORM-00.02.000-beta.1',
      sha256: 'a7e9027a1c9e6fb1f47e3d7d5a5be338031d27e412711019de353a632261fd57',
      notes: 'Soniva レコードウィジェット（2x2）、アプリの自動更新確認、イコライザーの数値表示強化、YouTube Music の再生時間・バッジ同期改善、UI 改善と不具合修正を含む公開ベータ版です。',
    },
    {
      tag: 'FORM-00.01.000-beta.1',
      name: 'Soniva — FORM 00.01.000-beta.1',
      channel: 'beta',
      publishedAt: '2026-12-27T13:47:14Z',
      apkName: 'Soniva-FORM-00.01.000-beta.1.apk',
      apkUrl: 'https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.01.000-beta.1/Soniva-FORM-00.01.000-beta.1.apk',
      size: 8517019,
      htmlUrl: 'https://github.com/SuperZero1288/Soniva/releases/tag/FORM-00.01.000-beta.1',
      sha256: 'b3b152140dc5594cff15db50d7d4a28f2af7f3c986f3da8799b8aa307fb926de',
      notes: '最初の公開ベータ版です。YouTube Music・SoundCloud・ローカル音声の統合再生、4つのテーマ、DSEE 補完とカスタムイコライザー、同期歌詞、ホームウィジェット、Discord 連携に対応しています。',
    },
  ];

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

  let releases = FALLBACK_RELEASES.slice();
  let filterChannel = 'all';
  let filterQuery = '';

  const toastEl = document.getElementById('toast');
  let toastTimer = null;

  function toast(msg) {
    if (!toastEl) return;
    toastEl.textContent = msg;
    toastEl.classList.add('is-show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => toastEl.classList.remove('is-show'), 1800);
  }

  function fmtSize(bytes) {
    return bytes > 0 ? `${(bytes / (1024 * 1024)).toFixed(1)} MB` : '';
  }

  function fmtDate(iso) {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '';
    return [d.getFullYear(), String(d.getMonth() + 1).padStart(2, '0'), String(d.getDate()).padStart(2, '0')].join('-');
  }

  function parseSha(body, asset) {
    if (asset && typeof asset.digest === 'string' && asset.digest.startsWith('sha256:')) {
      return asset.digest.slice(7).toLowerCase();
    }
    const m = typeof body === 'string' && body.match(/\b([a-f0-9]{64})\b/i);
    return m ? m[1].toLowerCase() : '';
  }

  function cleanNotes(body) {
    if (typeof body !== 'string') return '';
    return body
      .replace(/\r\n/g, '\n')
      .replace(/<details[\s\S]*?<\/details>/gi, '')
      .replace(/<\/?[a-z][^>]*>/gi, '')
      .trim();
  }

  function appendInline(parent, text) {
    let i = 0;
    let buf = '';
    const flush = () => { if (buf) { parent.appendChild(document.createTextNode(buf)); buf = ''; } };
    while (i < text.length) {
      if (text[i] === '`') {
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
      if (text[i] === '[') {
        const cb = text.indexOf(']', i + 1);
        if (cb > i + 1 && text[cb + 1] === '(') {
          const cp = text.indexOf(')', cb + 2);
          if (cp > cb + 2) {
            const label = text.slice(i + 1, cb);
            const url = text.slice(cb + 2, cp).trim();
            if (/^https?:\/\//.test(url)) {
              flush();
              const a = document.createElement('a');
              a.className = 'link-plain';
              a.href = url;
              a.target = '_blank';
              a.rel = 'noopener';
              a.textContent = label;
              parent.appendChild(a);
              i = cp + 1;
              continue;
            }
          }
        }
      }
      if (text[i] === '*' && text[i + 1] === '*') {
        const end = text.indexOf('**', i + 2);
        if (end > i + 2) {
          flush();
          const strong = document.createElement('strong');
          appendInline(strong, text.slice(i + 2, end));
          parent.appendChild(strong);
          i = end + 2;
          continue;
        }
      }
      buf += text[i++];
    }
    flush();
  }

  function renderNotesDom(container, raw) {
    container.replaceChildren();
    const text = (raw || '詳細は GitHub Releases をご覧ください。').trim();
    const frag = document.createDocumentFragment();
    let ul = null;
    const closeUl = () => { if (ul) { frag.appendChild(ul); ul = null; } };
    for (const line of text.split('\n')) {
      const t = line.trim();
      if (!t || /^-{3,}$/.test(t)) { closeUl(); continue; }
      const hm = /^#{1,3}\s+(.+)$/.exec(t);
      if (hm) {
        closeUl();
        const h4 = document.createElement('h4');
        appendInline(h4, hm[1].trim());
        frag.appendChild(h4);
        continue;
      }
      const bm = /^(\s*)[-*•]\s+(.+)$/.exec(line);
      if (bm) {
        if (!ul) ul = document.createElement('ul');
        const li = document.createElement('li');
        if (bm[1].length >= 2) li.className = 'sub-li';
        appendInline(li, bm[2].trim());
        ul.appendChild(li);
        continue;
      }
      closeUl();
      const p = document.createElement('p');
      appendInline(p, t);
      frag.appendChild(p);
    }
    closeUl();
    container.appendChild(frag);
  }

  async function copyText(text, msg) {
    try {
      await navigator.clipboard.writeText(text);
      toast(msg);
    } catch {
      toast('コピーできませんでした');
    }
  }

  // ---------- 1. ヒーロー再生プレビューのテーマ切替（サイト全体の色は落ち着いたまま固定） ----------
  const heroPlayer = document.getElementById('heroPlayer');
  const heroSegBtns = document.querySelectorAll('#heroThemeSeg button');
  const themeCards = document.querySelectorAll('[data-pick-theme]');

  function setPreviewTheme(theme) {
    if (!heroPlayer) return;
    heroPlayer.dataset.theme = theme;
    heroSegBtns.forEach((b) => {
      const on = b.dataset.theme === theme;
      b.classList.toggle('is-active', on);
      b.setAttribute('aria-selected', String(on));
    });
    themeCards.forEach((c) => {
      c.classList.toggle('is-active', c.dataset.pickTheme === theme);
    });
  }

  document.getElementById('heroThemeSeg')?.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-theme]');
    if (btn) setPreviewTheme(btn.dataset.theme);
  });

  themeCards.forEach((card) => {
    card.addEventListener('click', () => {
      setPreviewTheme(card.dataset.pickTheme);
      toast(`プレビューを ${card.querySelector('.shot-title')?.textContent || ''} に切り替えました`);
    });
  });

  // ---------- 2. ヒーロー再生プレビューのスペクトラムと曲切替 ----------
  const specWrap = document.getElementById('specBars');
  const specBars = [];
  if (specWrap) {
    for (let i = 0; i < 22; i++) {
      const b = document.createElement('span');
      b.className = 'spec-bar';
      b.style.height = `${14 + Math.round(Math.sin(i * 0.5) * 12 + 12)}%`;
      specWrap.appendChild(b);
      specBars.push(b);
    }
  }

  const DEMO_TRACKS = [
    { title: 'Midnight Resonance', artist: 'Soniva Session', source: 'YTM', bpm: 128, dur: 224 },
    { title: 'Parallel Signal', artist: 'SoundCloud Mix', source: 'SC', bpm: 142, dur: 198 },
    { title: 'Quiet Drift', artist: 'Local FLAC Archive', source: 'ローカル', bpm: 96, dur: 256 },
  ];
  let trackIdx = 0;
  let playing = true;
  let elapsedSec = 94;
  let tickPhase = 0;

  const demoTitle = document.getElementById('demoTitle');
  const demoArtist = document.getElementById('demoArtist');
  const demoSource = document.getElementById('demoSource');
  const demoBpm = document.getElementById('demoBpm');
  const demoProgress = document.getElementById('demoProgress');
  const demoElapsed = document.getElementById('demoElapsed');
  const demoDur = document.getElementById('demoDur');
  const demoPlay = document.getElementById('demoPlay');

  function fmtTime(sec) {
    const m = Math.floor(sec / 60);
    const s = Math.floor(sec % 60);
    return `${m}:${String(s).padStart(2, '0')}`;
  }

  function renderTrack() {
    const t = DEMO_TRACKS[trackIdx];
    if (demoTitle) demoTitle.textContent = t.title;
    if (demoArtist) demoArtist.textContent = t.artist;
    if (demoSource) demoSource.textContent = t.source;
    if (demoBpm) demoBpm.textContent = `${t.bpm} BPM`;
    if (demoDur) demoDur.textContent = fmtTime(t.dur);
    if (demoElapsed) demoElapsed.textContent = fmtTime(elapsedSec);
    if (demoProgress) demoProgress.style.width = `${Math.min(100, (elapsedSec / t.dur) * 100).toFixed(1)}%`;
  }

  demoPlay?.addEventListener('click', () => {
    playing = !playing;
    demoPlay.setAttribute('aria-pressed', String(playing));
    if (!playing) specBars.forEach((b) => { b.style.height = '8%'; });
  });
  document.getElementById('demoPrev')?.addEventListener('click', () => {
    trackIdx = (trackIdx + DEMO_TRACKS.length - 1) % DEMO_TRACKS.length;
    elapsedSec = 24;
    renderTrack();
  });
  document.getElementById('demoNext')?.addEventListener('click', () => {
    trackIdx = (trackIdx + 1) % DEMO_TRACKS.length;
    elapsedSec = 18;
    renderTrack();
  });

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
        specBars[i].style.height = `${Math.round(12 + wave * bassWeight * 68)}%`;
      }
    }, 250);
  }

  // ---------- 3. レコードウィジェット見本 ----------
  const recWidget = document.getElementById('recordWidget');
  const recBgBtn = document.getElementById('recBgBtn');
  const recShapeBtn = document.getElementById('recShapeBtn');
  const recNeedleBtn = document.getElementById('recNeedleBtn');
  const recStateDesc = document.getElementById('recStateDesc');
  let recBg = true;
  let recChip = false;
  let recNeedle = true;

  function syncRecord() {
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
      recNeedleBtn.textContent = recNeedle ? '針あり' : '針なし';
    }
    if (recStateDesc) {
      recStateDesc.textContent = !recBg
        ? '背景なし・盤面のみ（再生中に回転）'
        : `背景あり・${recChip ? 'チップ' : 'カード'}・${recNeedle ? '針あり' : '針なし'}（再生中に盤面が回転）`;
    }
  }
  recBgBtn?.addEventListener('click', () => { recBg = !recBg; syncRecord(); });
  recShapeBtn?.addEventListener('click', () => { if (recBg) { recChip = !recChip; syncRecord(); } });
  recNeedleBtn?.addEventListener('click', () => { if (recBg) { recNeedle = !recNeedle; syncRecord(); } });
  syncRecord();

  // ---------- 4. 10 バンドイコライザー & DSEE ----------
  const EQ_FREQS = ['31', '62', '125', '250', '500', '1K', '2K', '4K', '8K', '16K'];
  const EQ_PRESETS = {
    flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
    bass: [5, 4, 3, 1, 0, 0, 0, 1, 1, 0],
    vocal: [-1, -1, 0, 1, 3, 4, 3, 1, 0, -1],
  };
  const eqHost = document.getElementById('eqBands');
  const eqPresetBtns = document.querySelectorAll('[data-eq]');
  const eqInputs = [];
  const eqDbLabels = [];

  const fmtDb = (v) => (Number(v) > 0 ? `+${v}` : `${v}`);

  if (eqHost) {
    EQ_FREQS.forEach((freq) => {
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
      const vals = EQ_PRESETS[btn.dataset.eq];
      if (!vals) return;
      eqPresetBtns.forEach((b) => {
        const on = b === btn;
        b.classList.toggle('is-active', on);
        b.setAttribute('aria-selected', String(on));
      });
      vals.forEach((v, idx) => {
        if (eqInputs[idx]) eqInputs[idx].value = String(v);
        if (eqDbLabels[idx]) {
          eqDbLabels[idx].textContent = fmtDb(v);
          eqDbLabels[idx].classList.toggle('is-zero', v === 0);
        }
      });
    });
  });

  const dseeBtn = document.getElementById('dseeBtn');
  let dseeOn = true;
  dseeBtn?.addEventListener('click', () => {
    dseeOn = !dseeOn;
    dseeBtn.textContent = dseeOn ? 'DSEE ON' : 'DSEE OFF';
    dseeBtn.classList.toggle('is-on', dseeOn);
    dseeBtn.setAttribute('aria-pressed', String(dseeOn));
  });

  // ---------- 5. タブデザイン & 9色アプリアイコン ----------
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

  const swatchHost = document.getElementById('iconSwatches');
  const iconNameEl = document.getElementById('iconName');
  const logoBgs = document.querySelectorAll('.soniva-logo-svg .logo-bg');
  const logoFlowers = document.querySelectorAll('.soniva-logo-svg .logo-flower');
  const logoPlays = document.querySelectorAll('.soniva-logo-svg .logo-play');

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
        logoBgs.forEach((el) => el.setAttribute('fill', v.bg));
        logoFlowers.forEach((el) => el.setAttribute('fill', v.flower));
        logoPlays.forEach((el) => el.setAttribute('fill', v.play));
      });
      swatchHost.appendChild(btn);
    });
  }

  // ---------- 6. GitHub Releases 同期と過去バージョン一覧 ----------
  function parseGitHubReleases(items) {
    const out = [];
    for (const item of items) {
      if (!item || item.draft !== false || !Array.isArray(item.assets)) continue;
      const tag = item.tag_name;
      const channel = parseFormChannel(tag);
      if (!channel) continue;
      const expected = `Soniva-${tag}.apk`;
      const apk = item.assets.find((a) => a && a.name === expected && a.size > 0)
        || item.assets.find((a) => a && typeof a.name === 'string' && a.name.endsWith('.apk') && a.size > 0);
      if (!apk || typeof apk.browser_download_url !== 'string' || !apk.browser_download_url.startsWith(`${RELEASES_URL}/download/`)) continue;
      const htmlUrl = typeof item.html_url === 'string' && item.html_url.startsWith(`${RELEASES_URL}/tag/`)
        ? item.html_url
        : `${RELEASES_URL}/tag/${tag}`;
      out.push({
        tag,
        name: item.name || `Soniva — ${tag.replace('FORM-', 'FORM ')}`,
        channel,
        publishedAt: item.published_at || '',
        apkName: apk.name,
        apkUrl: apk.browser_download_url,
        size: apk.size,
        htmlUrl,
        sha256: parseSha(item.body, apk),
        notes: cleanNotes(item.body),
      });
    }
    out.sort((a, b) => Date.parse(b.publishedAt || 0) - Date.parse(a.publishedAt || 0));
    return out;
  }

  function renderLatest(rel) {
    if (!rel) return;
    const ver = rel.tag.replace('FORM-', 'FORM ');
    const ch = CH_LABEL[rel.channel] || rel.channel;
    const size = fmtSize(rel.size);
    const date = fmtDate(rel.publishedAt);

    document.getElementById('heroApkBtn').href = rel.apkUrl;
    document.getElementById('heroMeta').textContent = `${ver} · ${size} · Android 4.0 以降 · 無料・広告なし`;
    document.getElementById('latestVer').textContent = ver;
    document.getElementById('latestSub').textContent = `${ch} · ${date} · ${size} · Android 4.0 以降`;
    document.getElementById('latestApkBtn').href = rel.apkUrl;
    document.getElementById('latestNotesBtn').href = rel.htmlUrl;

    const shaBar = document.getElementById('latestShaBar');
    if (rel.sha256) {
      shaBar.style.display = 'flex';
      document.getElementById('latestShaText').textContent = `SHA-256: ${rel.sha256}`;
      document.getElementById('copyLatestSha').onclick = () => copyText(rel.sha256, 'SHA-256 をコピーしました');
    } else {
      shaBar.style.display = 'none';
    }
  }

  function renderArchive() {
    const list = document.getElementById('relList');
    if (!list) return;
    list.innerHTML = '';
    const q = filterQuery.trim().toLowerCase();
    const matched = releases.filter((r) => {
      if (filterChannel === 'stable' && r.channel !== 'stable') return false;
      if (filterChannel === 'beta' && r.channel !== 'beta') return false;
      if (filterChannel === 'other' && (r.channel === 'stable' || r.channel === 'beta')) return false;
      if (q && !r.tag.toLowerCase().includes(q) && !r.name.toLowerCase().includes(q)) return false;
      return true;
    });

    if (matched.length === 0) {
      list.innerHTML = '<div class="rel-row"><div class="rel-head"><span class="rel-meta">該当するバージョンはありません。</span></div></div>';
      return;
    }

    matched.forEach((rel, idx) => {
      const isLatest = releases[0] && rel.tag === releases[0].tag;
      const ver = rel.tag.replace('FORM-', 'FORM ');
      const ch = CH_LABEL[rel.channel] || rel.channel;
      const row = document.createElement('div');
      row.className = 'rel-row' + (idx === 0 && matched.length === 1 ? ' is-open' : '');

      row.innerHTML = `
        <div class="rel-head">
          <div class="rel-info" role="button" tabindex="0">
            <span class="rel-ver mono"></span>
            <span class="rel-ch"></span>
            <span class="rel-meta mono"></span>
          </div>
          <div class="rel-btns">
            <a class="btn-xs btn-xs-solid" target="_blank" rel="noopener">APK</a>
            <button class="btn-xs js-toggle" type="button">詳細</button>
          </div>
        </div>
        <div class="rel-body">
          <div class="rel-notes"></div>
          ${rel.sha256 ? '<div class="rel-sha"><span class="sha-text mono"></span><button class="btn-xs js-copy" type="button">コピー</button></div>' : ''}
          <a class="link-plain" target="_blank" rel="noopener">GitHub でリリースノートを見る</a>
        </div>
      `;
      row.querySelector('.rel-ver').textContent = ver;
      row.querySelector('.rel-ch').textContent = `${ch}${isLatest ? '（最新）' : ''}`;
      row.querySelector('.rel-meta').textContent = `${fmtDate(rel.publishedAt)} · ${fmtSize(rel.size)}`;
      row.querySelector('.btn-xs-solid').href = rel.apkUrl;
      renderNotesDom(row.querySelector('.rel-notes'), rel.notes);
      const shaEl = row.querySelector('.rel-sha .sha-text');
      if (shaEl) shaEl.textContent = `SHA-256: ${rel.sha256}`;
      row.querySelector('.link-plain').href = rel.htmlUrl;

      const copyBtn = row.querySelector('.js-copy');
      if (copyBtn) copyBtn.addEventListener('click', () => copyText(rel.sha256, `${ver} の SHA-256 をコピーしました`));
      const toggle = () => row.classList.toggle('is-open');
      row.querySelector('.rel-info').addEventListener('click', toggle);
      row.querySelector('.rel-info').addEventListener('keydown', (e) => {
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toggle(); }
      });
      row.querySelector('.js-toggle').addEventListener('click', toggle);
      list.appendChild(row);
    });
  }

  document.getElementById('channelSeg')?.addEventListener('click', (e) => {
    const btn = e.target.closest('[data-ch]');
    if (!btn) return;
    document.querySelectorAll('#channelSeg button').forEach((b) => b.classList.remove('is-active'));
    btn.classList.add('is-active');
    filterChannel = btn.dataset.ch;
    renderArchive();
  });

  document.getElementById('verSearch')?.addEventListener('input', (e) => {
    filterQuery = e.target.value;
    renderArchive();
  });

  async function syncReleases() {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 7000);
    try {
      const res = await fetch(`https://api.github.com/repos/${REPO}/releases?per_page=100`, {
        signal: ctrl.signal,
        credentials: 'omit',
      });
      if (!res.ok) return;
      const list = parseGitHubReleases(await res.json());
      if (list.length > 0) {
        releases = list;
        renderLatest(releases[0]);
        renderArchive();
        const status = document.getElementById('archiveStatus');
        if (status) {
          status.textContent =
            `GitHub Releases から全 ${releases.length} 件のバージョンを取得しました。インストール後の更新は、起動時の自動確認または「設定 → Soniva について → 更新を確認」からそのまま導入できます。`;
        }
      }
    } catch {
      // オフライン環境では内蔵フォールバックを表示
    } finally {
      clearTimeout(timer);
    }
  }

  renderLatest(releases[0]);
  renderArchive();
  syncReleases();
})();
