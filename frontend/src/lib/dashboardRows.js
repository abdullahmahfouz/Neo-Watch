// A malformed impact energy estimate (bad upstream data) would otherwise hand
// the UI Infinity/NaN, which corrupts every gauge sharing the same maxScore
// (ratio = score / maxScore becomes NaN for the whole list, not just this
// row). Treat a non-finite value as unknown rather than propagating it.
function normalizeRow(row) {
  return {
    ...row,
    impactEnergyMt: Number.isFinite(row.impactEnergyMt) ? row.impactEnergyMt : 0,
  }
}

// The dashboard should list each real object once, and only objects with a
// recorded close approach. Older backend builds could return the same NASA
// object twice (duplicate DB rows) and hazardous objects whose approaches had
// aged out ("0.00 Mt, closest approach —"). The backend now filters both, but
// the UI guards against it too so a stale backend can't clutter the list.
export function cleanDashboardRows(dashboard) {
  const seen = new Set()
  const rows = []
  for (const row of dashboard) {
    if (!row?.asteroid || !row.approach) continue
    const key = row.asteroid.nasaId ?? `row-${row.asteroid.id}`
    if (seen.has(key)) continue
    seen.add(key)
    rows.push(normalizeRow(row))
  }
  return rows
}
