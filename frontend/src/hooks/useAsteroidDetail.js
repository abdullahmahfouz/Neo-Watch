import { useEffect, useState } from 'react'
import { api } from '../api/client'

const NOTHING_LOADED = { asteroidId: null, history: [], impactEnergyHistory: [], status: 'idle' }

// Backs the Impact view: pulls full approach history and the impact-energy
// trend for one asteroid on demand. Both endpoints exist on the backend
// (NeoController) but had no UI consumer until now.
export function useAsteroidDetail(asteroidId) {
  const [loaded, setLoaded] = useState(NOTHING_LOADED)

  useEffect(() => {
    if (asteroidId == null) return
    let cancelled = false
    Promise.all([api.history(asteroidId), api.impactEnergyHistory(asteroidId)])
      .then(([history, impactEnergyHistory]) => {
        if (!cancelled) setLoaded({ asteroidId, history, impactEnergyHistory, status: 'ready' })
      })
      .catch(() => {
        if (!cancelled) setLoaded({ ...NOTHING_LOADED, asteroidId, status: 'error' })
      })
    return () => {
      cancelled = true
    }
  }, [asteroidId])

  // A result only counts for the asteroid it was fetched for, so switching
  // asteroids reads as loading straight away instead of showing the old one's data.
  if (asteroidId == null) return NOTHING_LOADED
  if (loaded.asteroidId !== asteroidId) return { ...NOTHING_LOADED, status: 'loading' }
  return loaded
}
