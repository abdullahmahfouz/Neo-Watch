import { useCallback, useEffect, useState } from 'react'
import { api } from '../api/client'
import { cleanDashboardRows } from '../lib/dashboardRows'

export function useAsteroidData() {
  const [rows, setRows] = useState([])
  const [status, setStatus] = useState('loading')
  const [error, setError] = useState(null)

  const load = useCallback(async () => {
    setStatus('loading')
    setError(null)
    try {
      const dashboard = await api.dashboard()
      const joined = cleanDashboardRows(dashboard)
      joined.sort((a, b) => b.impactEnergyMt - a.impactEnergyMt)
      setRows(joined)
      setStatus('ready')
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load NEO data')
      setStatus('error')
    }
  }, [])

  useEffect(() => {
    load()
  }, [load])

  return { rows, status, error, reload: load }
}
