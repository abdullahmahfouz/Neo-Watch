import { useCallback, useEffect, useState } from 'react'
import { api } from '../api/client'
import { cleanDashboardRows } from '../lib/dashboardRows'

export function useAsteroidData() {
  const [rows, setRows] = useState([])
  const [status, setStatus] = useState('loading')

  const load = useCallback(
    () =>
      api
        .dashboard()
        .then((dashboard) => {
          const joined = cleanDashboardRows(dashboard)
          joined.sort((a, b) => b.impactEnergyMt - a.impactEnergyMt)
          setRows(joined)
          setStatus('ready')
        })
        .catch(() => setStatus('error')),
    [],
  )

  // The first load needs no setStatus('loading'): that is already the initial state.
  useEffect(() => {
    load()
  }, [load])

  const reload = useCallback(() => {
    setStatus('loading')
    return load()
  }, [load])

  return { rows, status, reload }
}
