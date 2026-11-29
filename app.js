/* Browser side: displays data and calls the Java API. All scoring happens on the server. */
(() => {
  const $ = (id) => document.getElementById(id);
  const esc = Charts.esc;
  let state = null;
  let rates = { INR: 1 };
  let liveTimer = null;

  const inr = (n) => '₹' + Number(n).toLocaleString('en-IN', { maximumFractionDigits: 2 });
  const when = (ms) => new Date(ms).toLocaleString('en-IN', { timeZone: 'Asia/Kolkata', hour12: false });
  const STATUS = { APPROVED: ['Approved', 'success'], FLAGGED: ['Suspicious Alert', 'warning'], BLOCKED: ['Blocked', 'danger'] };
  const pill = (s) => `<span class="pill pill-${STATUS[s][1]}">${STATUS[s][0]}</span>`;
  const words = (s) => (s || '').replaceAll('_', ' ').toLowerCase();

  function toast(message, bad) {
    const el = document.createElement('div');
    el.className = 'toast' + (bad ? ' toast-error' : '');
    el.textContent = message;
    $('toastContainer').appendChild(el);
    setTimeout(() => el.remove(), 4000);
  }

  async function api(path, body) {
    const options = body === undefined ? {} :
      { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
    const response = await fetch('/api/' + path, options);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Request failed');
    return data;
  }

  /* Runs an action, reloads the data and reports any error. */
  async function run(action) {
    try {
      await action();
      await refresh();
    } catch (error) {
      toast(error.message, true);
    }
  }

  async function refresh() {
    try {
      state = await api('state');
      $('syncStatusBadge').textContent = 'Backend connected';
    } catch (error) {
      $('syncStatusBadge').textContent = 'Backend offline';
      throw error;
    }
    render();
  }

  async function loadRates() {
    const fx = await api('fx');
    rates = fx.ratesToInr;
    $('fxRateHint').textContent = fx.source === 'live-api' ? 'Live FX rates loaded.' : 'Using built-in fallback FX rates.';
    previewInr();
  }

  const previewInr = () => {
    $('txInrPreview').textContent = 'Converted Total: ' + inr($('txAmount').value * (rates[$('txCurrency').value] || 1));
  };

  const kpis = (id, items) => {
    $(id).innerHTML = items.map(([label, value]) =>
      `<div class="card kpi"><span>${label}</span><strong>${value}</strong></div>`).join('');
  };

  function render() {
    const all = state.transactions;
    const mine = all.filter((t) => t.account === state.user.account);
    const alerts = mine.filter((t) => t.status !== 'APPROVED' && !t.userResponse && t.review === 'PENDING');
    const detected = all.filter((t) => t.status !== 'APPROVED');
    const pending = detected.filter((t) => t.review === 'PENDING');
    const active = state.versions.find((v) => v.version === state.activeVersion);

    $('userAlertBadge').textContent = alerts.length;
    $('adminQueueBadge').textContent = pending.length;
    $('activeModelBadge').textContent = `Model ${active.version} · ${words(state.config.algorithm)}`;
    $('alertHeaderPill').textContent = `${alerts.length} Active Alerts`;

    kpis('userKpiGrid', [['My transactions', mine.length], ['Active alerts', alerts.length],
      ['Blocked', mine.filter((t) => t.status === 'BLOCKED').length],
      ['Approved value', inr(mine.filter((t) => t.status === 'APPROVED').reduce((s, t) => s + t.amountInr, 0))]]);
    kpis('adminKpiGrid', [['Screened', all.length], ['Detected', detected.length], ['Pending review', pending.length],
      ['Amount blocked', inr(all.filter((t) => t.status === 'BLOCKED').reduce((s, t) => s + t.amountInr, 0))]]);

    $('userAlertsList').innerHTML = alerts.length ? alerts.map((t) => `
      <div class="alert-item">
        <div><strong>${esc(t.merchant)}</strong> · ${inr(t.amountInr)} ${pill(t.status)}</div>
        <small>${esc(t.id)} · ${when(t.timestamp)} · Score ${t.riskScore}</small>
        <small>Signals: ${esc(t.factors.slice(0, 3).map((f) => f.label).join(', '))}</small>
        <div class="alert-actions">
          <button class="btn btn-outline btn-xs" data-respond="me" data-id="${esc(t.id)}">Yes, this was me</button>
          <button class="btn btn-danger btn-xs" data-respond="fraud" data-id="${esc(t.id)}">No, report fraud</button>
        </div>
      </div>`).join('') : '<p class="empty">No alerts waiting for you.</p>';

    renderUserTable();
    renderCases();
    renderCharts();
    renderConfig();
    renderAlgorithms(active);
  }

  function renderUserTable() {
    const filter = $('userTxStatusFilter').value;
    const rows = state.transactions.filter((t) => t.account === state.user.account &&
      (filter === 'ALL' || t.status === filter));
    $('userTxTableBody').innerHTML = rows.map((t) => `<tr>
      <td>${esc(t.id)}</td><td>${when(t.timestamp)}</td><td>${esc(t.merchant)}</td>
      <td>${esc(t.location)} / ${esc(words(t.device))}</td><td>${inr(t.amountInr)}</td>
      <td>${t.riskScore}</td><td>${pill(t.status)}</td></tr>`).join('')
      || '<tr><td colspan="7" class="empty">No transactions.</td></tr>';
  }

  function renderCases() {
    const query = $('adminSearchInput').value.trim().toLowerCase();
    const status = $('adminStatusFilter').value;
    const review = $('adminReviewFilter').value;
    const rows = state.transactions.filter((t) =>
      (status === 'ALL' || (status === 'DETECTED' ? t.status !== 'APPROVED' : t.status === status)) &&
      (review === 'ALL' || t.review === review) &&
      [t.id, t.customer, t.merchant, t.location].join(' ').toLowerCase().includes(query));
    $('adminCasesTableBody').innerHTML = rows.map((t) => `<tr>
      <td>${esc(t.id)}</td><td>${esc(t.customer)}</td><td>${esc(t.merchant)}<br><small>${esc(t.location)}</small></td>
      <td>${inr(t.amountInr)}</td><td>${t.riskScore}</td><td>${pill(t.status)}</td><td>${words(t.review)}</td>
      <td><button class="btn btn-outline btn-xs" data-inspect="${esc(t.id)}">Inspect</button></td></tr>`).join('')
      || '<tr><td colspan="8" class="empty">No matching cases.</td></tr>';
  }

  function renderCharts() {
    const days = new Map();
    [...state.transactions].sort((a, b) => a.timestamp - b.timestamp).forEach((t) => {
      const label = new Date(t.timestamp).toLocaleDateString('en-IN', { timeZone: 'Asia/Kolkata', day: '2-digit', month: 'short' });
      if (!days.has(label)) days.set(label, { label, APPROVED: 0, FLAGGED: 0, BLOCKED: 0 });
      days.get(label)[t.status]++;
    });
    Charts.stacked($('trendChartContainer'), [...days.values()].slice(-7));

    const c = state.config;
    Charts.bars($('histogramChartContainer'), Array.from({ length: 10 }, (_, i) => {
      const low = i * 10;
      const high = i === 9 ? 100 : low + 9;
      return {
        label: `${low}-${high}`,
        value: state.transactions.filter((t) => t.riskScore >= low && t.riskScore <= high).length,
        color: low >= c.blockThreshold ? '#c62828' : low >= c.flagThreshold ? '#ef8f00' : '#138808'
      };
    }));
    $('histogramChartContainer').insertAdjacentHTML('beforeend',
      `<p class="legend">Flag at ${c.flagThreshold} · Block at ${c.blockThreshold}</p>`);

    const detected = state.transactions.filter((t) => t.status !== 'APPROVED');
    const count = (values) => Object.entries(values.reduce((m, v) => ({ ...m, [v]: (m[v] || 0) + 1 }), {}))
      .map(([label, value]) => ({ label, value })).sort((a, b) => b.value - a.value);
    Charts.bars($('categoryChartContainer'), count(detected.map((t) => t.category)), '#1a3c8f');
    Charts.bars($('featureChartContainer'),
      count(detected.flatMap((t) => t.factors.slice(0, 3).map((f) => f.label))), '#e8710a');
  }

  const SLIDERS = { wAmount: 'amount', wGeo: 'geo', wDevice: 'device', wVelocity: 'velocity', wCategory: 'category', wTime: 'time' };
  let configDirty = false; // do not overwrite settings the admin is still editing

  function sliderLabels() {
    $('cfgFlagVal').textContent = $('cfgFlagThreshold').value;
    $('cfgBlockVal').textContent = $('cfgBlockThreshold').value;
    $('cfgSensitivityVal').textContent = Number($('cfgSensitivity').value).toFixed(2) + 'x';
    Object.keys(SLIDERS).forEach((id) => { $(id + 'Val').textContent = Number($(id).value).toFixed(2); });
  }

  function renderConfig() {
    const c = state.config;
    if (!configDirty) {
      $('cfgAlgorithm').value = c.algorithm;
      $('cfgMaxSafeAmount').value = c.maxSafeAmount;
      $('cfgFlagThreshold').value = c.flagThreshold;
      $('cfgBlockThreshold').value = c.blockThreshold;
      $('cfgVelocityLimit').value = c.velocityLimit;
      $('cfgSensitivity').value = c.sensitivity;
      Object.entries(SLIDERS).forEach(([id, key]) => { $(id).value = c.weights[key]; });
      sliderLabels();
    }
    $('configSavedBadge').textContent = configDirty ? 'Unsaved' : 'Saved';
    $('configAuditLog').innerHTML = state.audit.map((a) => `<div class="list-item">
      <strong>${esc(a.action)}</strong><small>${when(a.timestamp)}</small><span>${esc(a.detail)}</span></div>`).join('');
  }

  function renderAlgorithms(active) {
    const m = state.metrics;
    const pct = (v) => (v * 100).toFixed(1) + '%';
    $('algoVersionPill').textContent = active.version;
    $('algoPerformanceSummary').innerHTML = [['Precision', pct(m.precision)], ['Recall', pct(m.recall)],
      ['F1 Score', pct(m.f1)], ['Labelled cases', m.labeled]]
      .map(([k, v]) => `<div><span>${k}</span><strong>${v}</strong></div>`).join('');
    $('algoVersionList').innerHTML = state.versions.map((v) => `<div class="list-item">
      <strong>${esc(v.version)} · ${esc(words(v.algorithm))}</strong>
      <small>${v.createdAt ? when(v.createdAt) : ''} · ${v.feedbackUsed} feedback cases</small>
      <span>${esc(v.notes)}</span>
      ${v.version === state.activeVersion ? '<span class="pill pill-success">Active</span>'
        : `<button class="btn btn-outline btn-xs" data-activate="${esc(v.version)}">Roll back to this</button>`}
      </div>`).join('');
  }

  function openCase(id) {
    const t = state.transactions.find((x) => x.id === id);
    const max = Math.max(1, ...t.factors.map((f) => f.points));
    $('caseModalTitle').textContent = 'Case ' + t.id;
    $('caseModalSubtitle').textContent = `${t.customer} · ${when(t.timestamp)}`;
    $('caseModalBody').innerHTML = `
      <p><strong>${esc(t.merchant)}</strong> · ${inr(t.amountInr)} (${esc(t.currency)} ${t.amount}) ${pill(t.status)}</p>
      <p>${esc(t.location)} · ${esc(words(t.device))} · ${esc(t.category)} · Score ${t.riskScore} · Model ${esc(t.modelVersion)}</p>
      <p>Review: ${words(t.review)} · Customer reply: ${words(t.userResponse) || 'none'}</p>
      <h3>Why this score</h3>` + (t.factors.map((f) => `<div class="bar-row"><span>${esc(f.label)}</span>
        <div class="bar-track"><i style="width:${(f.points / max) * 100}%;background:#e8710a"></i></div>
        <b>+${f.points}</b></div>`).join('') || '<p class="empty">No significant risk signals.</p>');
    $('caseModalFooter').innerHTML = `
      <button class="btn btn-danger btn-sm" data-review="CONFIRMED_FRAUD" data-id="${esc(t.id)}">Confirm Fraud</button>
      <button class="btn btn-outline btn-sm" data-review="FALSE_POSITIVE" data-id="${esc(t.id)}">Mark False Positive</button>`;
    $('caseModal').classList.remove('hidden');
  }

  const closeModal = () => $('caseModal').classList.add('hidden');

  /* ---------- events ---------- */
  function showRole(role) {
    ['user', 'admin'].forEach((r) => {
      $(r + 'Portal').classList.toggle('active', r === role);
      const button = $(r === 'user' ? 'switchUserRoleBtn' : 'switchAdminRoleBtn');
      button.classList.toggle('active', r === role);
      button.setAttribute('aria-selected', r === role);
    });
  }
  $('switchUserRoleBtn').onclick = () => showRole('user');
  $('switchAdminRoleBtn').onclick = () => showRole('admin');

  document.querySelectorAll('.subnav-btn').forEach((button) => {
    button.onclick = () => {
      document.querySelectorAll('.subnav-btn').forEach((b) => b.classList.toggle('active', b === button));
      document.querySelectorAll('.admin-tab').forEach((tab) =>
        tab.classList.toggle('active', tab.id === 'adminTab-' + button.dataset.adminTab));
    };
  });

  const PRESETS = {
    normal: [480, 'INR', 'DMart Ready Mumbai', 'Retail', 'Mumbai, MH', 'known_upi', '14'],
    suspicious: [1800, 'USD', 'Dubai Duty Free Electronics', 'Electronics', 'Dubai, UAE', 'new_device', '14'],
    critical: [485000, 'INR', 'CoinSwap Exchange', 'Crypto', 'Moscow, RU', 'vpn_proxy', '3']
  };
  const FIELDS = ['txAmount', 'txCurrency', 'txMerchant', 'txCategory', 'txLocation', 'txDevice', 'txHour'];
  document.querySelectorAll('.preset-btn').forEach((button) => {
    button.onclick = () => {
      PRESETS[button.dataset.preset].forEach((value, i) => { $(FIELDS[i]).value = value; });
      $('txBurst').checked = false;
      previewInr();
    };
  });
  $('txAmount').oninput = previewInr;
  $('txCurrency').onchange = previewInr;

  $('transactionForm').onsubmit = (event) => {
    event.preventDefault();
    run(async () => {
      const t = await api('transactions', {
        amount: Number($('txAmount').value), currency: $('txCurrency').value, merchant: $('txMerchant').value,
        category: $('txCategory').value, location: $('txLocation').value, device: $('txDevice').value,
        hour: $('txHour').value, burst: $('txBurst').checked
      });
      const box = $('lastScreeningResult');
      box.className = 'screening-result result-' + t.status;
      box.innerHTML = `${pill(t.status)} <strong>${esc(t.id)}</strong> · Risk score ${t.riskScore}/100
        <br><small>${esc(t.factors.slice(0, 3).map((f) => f.label).join(', ') || 'No significant risk signals')}</small>`;
    });
  };

  $('userTxStatusFilter').onchange = renderUserTable;
  $('adminSearchInput').oninput = renderCases;
  $('adminStatusFilter').onchange = renderCases;
  $('adminReviewFilter').onchange = renderCases;

  document.addEventListener('click', (event) => {
    const button = event.target.closest('button');
    if (!button) return;
    const d = button.dataset;
    if (d.respond) run(async () => { await api(`transactions/${d.id}/respond`, { response: d.respond }); toast('Response recorded'); });
    if (d.inspect) openCase(d.inspect);
    if (d.review) run(async () => { await api(`transactions/${d.id}/review`, { decision: d.review }); closeModal(); toast('Case updated'); });
    if (d.activate) run(async () => { await api('model/activate', { version: d.activate }); configDirty = false; toast('Model ' + d.activate + ' is active'); });
  });

  $('closeCaseModalBtn').onclick = closeModal;
  $('caseModal').onclick = (e) => { if (e.target === $('caseModal')) closeModal(); };
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeModal(); });

  $('configForm').oninput = () => { configDirty = true; sliderLabels(); $('configSavedBadge').textContent = 'Unsaved'; };
  $('configForm').onsubmit = (event) => {
    event.preventDefault();
    run(async () => {
      const weights = {};
      Object.entries(SLIDERS).forEach(([id, key]) => { weights[key] = Number($(id).value); });
      await api('config', {
        algorithm: $('cfgAlgorithm').value, maxSafeAmount: Number($('cfgMaxSafeAmount').value),
        flagThreshold: Number($('cfgFlagThreshold').value), blockThreshold: Number($('cfgBlockThreshold').value),
        velocityLimit: Number($('cfgVelocityLimit').value), sensitivity: Number($('cfgSensitivity').value), weights
      });
      configDirty = false;
      $('configConfirmation').textContent = 'Settings saved. New transactions use them immediately.';
      $('configConfirmation').classList.remove('hidden');
    });
  };
  $('recalculateAllBtn').onclick = () => run(async () => {
    const result = await api('rescore', {});
    toast(`Re-scored ${result.rescored} transactions using the saved settings`);
  });

  $('algoUpdateForm').onsubmit = (event) => {
    event.preventDefault();
    run(async () => {
      const v = await api('model/train', {
        algorithm: $('algoTargetType').value, learningRate: Number($('algoLearningRate').value), notes: $('algoNotes').value
      });
      configDirty = false;
      $('algoUpdateResult').textContent = `${v.version} trained on ${v.feedbackUsed} labelled cases and deployed.`;
      $('algoUpdateResult').classList.remove('hidden');
    });
  };

  $('simulateBatchBtn').onclick = () => run(() => api('simulate', { count: 8 }));
  $('exportCsvBtn').onclick = () => { window.location.href = '/api/export.csv'; };
  $('resetDemoBtn').onclick = () => {
    if (confirm('Delete current data and restore the demo data?')) {
      run(async () => { await api('reset', {}); configDirty = false; toast('Demo data restored'); });
    }
  };
  $('liveStreamToggleBtn').onclick = () => {
    if (liveTimer) { clearInterval(liveTimer); liveTimer = null; }
    else liveTimer = setInterval(() => run(() => api('simulate', { count: 1 })), 5000);
    $('liveStreamToggleBtn').textContent = 'Live Feed: ' + (liveTimer ? 'ON' : 'OFF');
  };

  setInterval(() => {
    $('liveClockBadge').textContent = new Date().toLocaleTimeString('en-IN', { timeZone: 'Asia/Kolkata', hour12: false }) + ' IST';
  }, 1000);

  run(loadRates); // run() also loads the application state afterwards
})();
