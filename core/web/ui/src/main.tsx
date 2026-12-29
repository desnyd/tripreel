import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { createRoot } from 'react-dom/client'
import { ApiFail, call, type TripSummary } from './api'
import { TripPage } from './TripPage'

const tripInHash = () => decodeURIComponent(location.hash.match(/^#\/trip\/(.+)$/)?.[1] ?? '')

function App() {
  const [paired, setPaired] = useState(true)
  const [tripId, setTripId] = useState(tripInHash)
  useEffect(() => {
    const onHash = () => setTripId(tripInHash())
    addEventListener('hashchange', onHash)
    return () => removeEventListener('hashchange', onHash)
  }, [])
  const needPair = useCallback(() => setPaired(false), [])
  if (!paired) return <Pair onDone={() => setPaired(true)} />
  return tripId ? <TripPage key={tripId} id={tripId} needPair={needPair} /> : <TripList needPair={needPair} />
}

function Pair({ onDone }: { onDone: () => void }) {
  const [code, setCode] = useState('')
  const [error, setError] = useState('')
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    try {
      await call('/pair', { code })
      onDone()
    } catch (x) {
      setError((x as Error).message)
      setCode('')
    }
  }
  return (
    <main className="narrow">
      <h1>配对这台电脑</h1>
      <form className="pair" onSubmit={submit}>
        <label htmlFor="code">输入手机上显示的 6 位配对码</label>
        <input id="code" className="code" autoFocus inputMode="numeric" autoComplete="off" maxLength={6} required
          value={code} onChange={e => setCode(e.target.value.replace(/\D/g, ''))} />
        <button className="primary">配对</button>
        <p role="alert" className="error">{error}</p>
      </form>
    </main>
  )
}

function TripList({ needPair }: { needPair: () => void }) {
  const [trips, setTrips] = useState<TripSummary[]>()
  const [note, setNote] = useState('正在读取…')
  const load = useCallback(async () => {
    try {
      const { body } = await call<TripSummary[]>('/trips')
      setTrips(body)
      setNote(body.length ? '' : '还没有行程，先在手机上建一个')
    } catch (x) {
      if ((x as ApiFail).status === 401) needPair()
      else setNote((x as Error).message) // 上次读到的列表留着
    }
  }, [needPair])
  useEffect(() => { document.title = 'tripreel'; load() }, [load])
  return (
    <main className="narrow">
      <header className="bar"><h1>行程</h1><button onClick={load}>刷新</button></header>
      <p role="status">{note}</p>
      <ul className="trips">
        {trips?.map(t => (
          <li key={t.id}>
            <a href={'#/trip/' + encodeURIComponent(t.id)}>
              <strong>{t.name}</strong>
              <span>{[t.route, t.startDate ?? '日期未定', `${t.days} 天`].filter(Boolean).join(' · ')}</span>
            </a>
          </li>
        ))}
      </ul>
    </main>
  )
}

createRoot(document.getElementById('root')!).render(<App />)
