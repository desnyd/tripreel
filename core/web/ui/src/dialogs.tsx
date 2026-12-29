import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { call, STAY, type DayView, type EditOp, type Guide, type Place, type StayType, type StopView, type TripView } from './api'

type Edit = (op: EditOp, done?: { text: string }) => Promise<boolean>

function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => { ref.current!.showModal() }, [])
  return (
    <dialog ref={ref} onClose={onClose} aria-label={title}>
      <header><h2>{title}</h2><button type="button" onClick={() => ref.current!.close()}>关闭</button></header>
      {children}
    </dialog>
  )
}

const pad = (m?: number) => m != null && m < 1440 ? `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}` : ''
/** 没动过就原样送回：跨到第二天的时间输入框显示不了，不能因此丢掉。 */
const minutes = (text: string, was?: number) =>
  text === pad(was) ? was ?? null : text ? +text.slice(0, 2) * 60 + +text.slice(3, 5) : null

function PlaceSearch({ initial, city: initialCity, onPick, onText }: {
  initial: string; city: string; onPick: (p: Place) => void; onText?: (q: string) => void
}) {
  const [q, setQ] = useState(initial)
  const [city, setCity] = useState(initialCity)
  const [found, setFound] = useState<Place[]>()
  const [note, setNote] = useState('')
  const search = async (e: FormEvent) => {
    e.preventDefault()
    setNote('搜索中…')
    try {
      const { body } = await call<Place[]>('/places?' + new URLSearchParams({ q, city }))
      setFound(body)
      setNote(body.length ? '' : '没有结果，换个名称或城市试试')
    } catch (x) { setFound(undefined); setNote((x as Error).message) }
  }
  return (
    <form className="search" onSubmit={search}>
      <label>地点 <input required value={q} onChange={e => { setQ(e.target.value); onText?.(e.target.value) }} /></label>
      <label>城市 <input value={city} onChange={e => setCity(e.target.value)} /></label>
      <button className="primary">搜索</button>
      <p role="status">{note}</p>
      <ul>{found?.map(p => (
        <li key={p.id}><button type="button" onClick={() => onPick(p)}><strong>{p.name}</strong><span className="soft">{STAY[p.type]} · {p.address}</span></button></li>
      ))}</ul>
    </form>
  )
}

const Types = () => Object.entries(STAY).map(([k, label]) => <option key={k} value={k}>{label}</option>)

export function EditStopDialog({ view, trip, edit, onClose }: { view: StopView; trip: TripView; edit: Edit; onClose: () => void }) {
  const { stop } = view
  const day = trip.days.find(d => d.id === stop.dayId)
  const save = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const f = new FormData(e.currentTarget)
    const text = (k: string) => String(f.get(k) ?? '').trim()
    const ok = await edit({
      type: 'saveStop', stopId: stop.id, dayId: text('day'), name: text('name'), type_: text('type') as StayType,
      startMinutes: minutes(text('start'), stop.startMinutes), endMinutes: minutes(text('end'), stop.endMinutes),
      ticketYuan: text('ticket') ? +text('ticket') : null, notes: text('notes') || null,
    }, { text: '已保存' })
    if (ok) onClose()
  }
  const locate = async (place: Place | null) => {
    if (await edit({ type: 'locate', stopId: stop.id, place }, { text: place ? `已定位到「${place.name}」` : '已确认位置' })) onClose()
  }
  return (
    <Dialog title="编辑地点" onClose={onClose}>
      <form className="fields" onSubmit={save}>
        <label className="full">名称 <input name="name" required defaultValue={stop.name} /></label>
        <label>类型 <select name="type" defaultValue={stop.type}><Types /></select></label>
        <label>哪一天 <select name="day" defaultValue={stop.dayId}>{trip.days.map(d => <option key={d.id} value={d.id}>第 {d.index} 天</option>)}</select></label>
        <label>到达 <input name="start" type="time" defaultValue={pad(stop.startMinutes)} /></label>
        <label>离开 <input name="end" type="time" defaultValue={pad(stop.endMinutes)} /></label>
        <label>门票（元/人） <input name="ticket" type="number" min="0" step="any" defaultValue={stop.ticketYuan} /></label>
        <label className="full">备注 <textarea name="notes" rows={2} defaultValue={stop.notes} /></label>
        <button className="primary full">保存</button>
      </form>
      {view.suspect && <p className="error row">高德找到的是「{stop.matchedName}」，请确认<button onClick={() => locate(null)}>就是这里</button></p>}
      <details open={!view.at || view.suspect}>
        <summary>{view.at ? '位置不对？重新搜索' : '还没定位，搜索位置'}</summary>
        <PlaceSearch initial={stop.name} city={day?.city ?? trip.city ?? ''} onPick={locate} />
      </details>
    </Dialog>
  )
}

export function AddStopDialog({ day, city, edit, onClose }: { day: DayView; city: string; edit: Edit; onClose: () => void }) {
  const [type, setType] = useState<StayType | ''>('')
  const [start, setStart] = useState('')
  const [name, setName] = useState('')
  const [added, setAdded] = useState(0)
  const [note, setNote] = useState('')
  const add = async (place: Place | null) => {
    const label = place?.name ?? name.trim()
    if (!label) { setNote('先填地点名称'); return }
    const ok = await edit({
      type: 'addStop', dayId: day.id, name: label, type_: type || place?.type || 'Attraction', startMinutes: minutes(start), place,
    })
    if (!ok) { setNote('没加上，请再试一次'); return }
    setNote(`✓ 已加「${label}」，可以接着加`)
    setStart(''); setName(''); setAdded(n => n + 1)
  }
  return (
    <Dialog title={`给第 ${day.index} 天加地点`} onClose={onClose}>
      <div className="fields">
        <label>类型 <select value={type} onChange={e => setType(e.target.value as StayType | '')}><option value="">按搜索结果</option><Types /></select></label>
        <label>到达（不填就接着上一站） <input type="time" value={start} onChange={e => setStart(e.target.value)} /></label>
      </div>
      <PlaceSearch key={added} initial="" city={city} onPick={add} onText={setName} />
      <p className="row"><button onClick={() => add(null)}>不搜索，只加名称</button><span role="status">{note}</span></p>
    </Dialog>
  )
}

/** 景点介绍和攻略：手机里存过的直接显示，没有的点按钮才让 AI 生成。 */
export function GuideDialog({ tripId, view, onClose }: { tripId: string; view: StopView; onClose: () => void }) {
  const { stop } = view
  const path = `/trips/${encodeURIComponent(tripId)}/stops/${encodeURIComponent(stop.id)}/guide`
  const [guide, setGuide] = useState<Guide | null>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const load = async (post?: object) => {
    setBusy(true); setError('')
    try { setGuide((await call<Guide | null>(path, post)).body) } catch (e) { setError((e as Error).message) } finally { setBusy(false) }
  }
  useEffect(() => { load() }, [path])
  const list = (title: string, items: string[]) => items.length > 0 && (
    <><h3>{title}</h3><ol className="guide">{items.map((t, i) => <li key={i}>{t}</li>)}</ol></>
  )
  return (
    <Dialog title={stop.name} onClose={onClose}>
      {!guide?.intro && stop.intro && <p>{stop.intro}</p>}
      {guide && !guide.known && <p className="soft">AI 不熟悉这个地方，没有生成攻略。</p>}
      {guide?.known && <>
        <p>{guide.intro}</p>
        <p className="soft">{[guide.duration && `建议游玩 ${guide.duration}`, guide.bestTime && `最佳时间 ${guide.bestTime}`].filter(Boolean).join(' · ')}</p>
        {list('看点', guide.highlights)}
        {list('经典玩法', guide.route)}
        {list('提示', guide.tips)}
        <p className="soft">AI 生成，出发前请核实开放时间和价格。</p>
      </>}
      {!guide && <button className="primary" disabled={busy} onClick={() => load({})}>{busy ? '请稍等…' : '✨ 生成景点攻略'}</button>}
      {error && <p role="alert" className="error">{error}</p>}
    </Dialog>
  )
}
