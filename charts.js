/* Simple dependency-free bar charts. */
const Charts = (() => {
  const esc = (v) => String(v ?? '').replace(/[&<>"']/g,
    (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  function bars(el, rows, color) {
    const max = Math.max(1, ...rows.map((r) => r.value));
    el.innerHTML = rows.length ? rows.map((r) => `
      <div class="bar-row"><span>${esc(r.label)}</span>
        <div class="bar-track"><i style="width:${(r.value / max) * 100}%;background:${r.color || color}"></i></div>
        <b>${r.value}</b></div>`).join('') : '<p class="empty">No data yet.</p>';
  }

  function stacked(el, days) {
    const max = Math.max(1, ...days.map((d) => d.APPROVED + d.FLAGGED + d.BLOCKED));
    el.innerHTML = '<div class="stack-chart">' + days.map((d) => `
      <div class="stack-col" title="${esc(d.label)}: ${d.APPROVED} approved, ${d.FLAGGED} flagged, ${d.BLOCKED} blocked">
        <div class="stack">${['BLOCKED', 'FLAGGED', 'APPROVED'].map((s) =>
          `<i class="seg-${s}" style="height:${(d[s] / max) * 100}%"></i>`).join('')}</div>
        <small>${esc(d.label)}</small></div>`).join('') +
      '</div><p class="legend"><i class="seg-APPROVED"></i>Approved <i class="seg-FLAGGED"></i>Flagged <i class="seg-BLOCKED"></i>Blocked</p>';
  }

  return { bars, stacked, esc };
})();
