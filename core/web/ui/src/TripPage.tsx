import { useCallback, useEffect, useMemo, useRef, useState, type DragEvent } from 'react'
import { ApiFail, call, STAY, type DayView, type EditOp, type LegView, type StopView, type TripView } from './api'
import { AddStopDialog, EditStopDialog, GuideDialog } from './dialogs'
import { MapPane, dayColor, type Focus } from './MapPane'

export const clock = (m: number) => `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}`

interface Toast { text: string; undo?: () => void }

export function TripPage({ id, needPair }: { id: string; needPair: () => void }) {
  const [trip, setTrip] = useState<TripView>()
  const [offline, setOffline] = useState('')
  const [toast, setToast] = useState<Toast>()
  const [saving, setSaving] = useState(0)
  const [editing, setEditing] = useState<string>()
  const [guideFor, setGuideFor] = useState<string>()
  const [addingTo, setAddingTo] = useState<string>()
  const [focus, setFocus] = useState<Focus>()
  const [selected, setSelected] = useState<string>()
  const latest = useRef<{ trip?: TripView; tag: string | null }>({ tag: null })
  const queue = useRef<Promise<unknown>>(Promise.resolve())
  const path = '/trips/' + encodeURIComponent(id)

  const accept = useCallback((view: TripView, tag: string | null) => {
    latest.current = { trip: view, tag }
    setTrip(view)
    setOffline('')
  }, [])

  const failed = useCallback((x: unknown) => {
    const e = x as ApiFail
    if (e.status === 401) needPair()
    else if (e.status === 0 || e.status === 404) setOffline(e.message)
    else setToast({ text: e.message })
  }, [needPair])

  const load = useCallback(async (auto: boolean) => {
    const had = latest.current.tag
    try {
      const r = await call<TripView>(`${path}?${auto ? 'auto=1&' : ''}have=${had ?? ''}`)
      // 等回应的工夫里刚保存过，这份就是旧的
      if (latest.current.tag !== had) return
      if (r.status === 204) setOffline('')
      else accept(r.body, r.tag)
    } catch (x) { failed(x) }
  }, [path, accept, failed])

  // 路线核对和手机上的改动会自己出现；切到别的标签页就不问了
  useEffect(() => {
    load(false)
    const timer = setInterval(() => { if (!document.hidden) load(true) }, 4000)
    const onShow = () => { if (!document.hidden) load(false) }
    document.addEventListener('visibilitychange', onShow)
    return () => { clearInterval(timer); document.removeEventListener('visibilitychange', onShow) }
  }, [load])

  useEffect(() => { if (trip) document.title = trip.name }, [trip?.name])
  useEffect(() => {
    if (!toast) return
    const timer = setTimeout(() => setToast(undefined), toast.undo ? 10_000 : 5000)
    return () => clearTimeout(timer)
  }, [toast])

  /** 一次只发一个改动，每次都带上最新版本。返回是否成功。 */
  const edit = useCallback((op: EditOp, done?: Toast): Promise<boolean> => {
    const run = async () => {
      setSaving(n => n + 1)
      try {
        const r = await call<TripView>(path + '/edits', { version: latest.current.trip?.version ?? '', op: wire(op) })
        accept(r.body, r.tag)
        setToast(done)
        return true
      } catch (x) {
        failed(x)
        if ((x as ApiFail).status === 409) await load(false)
        return false
      } finally { setSaving(n => n - 1) }
    }
    const next = queue.current.then(run)
    queue.current = next
    return next
  }, [path, accept, failed, load])

  const allStops = useMemo(() => trip?.days.flatMap(d => d.stops) ?? [], [trip])
  const legInto = useMemo(() => new Map(trip?.legs.map(l => [l.to, l])), [trip])

  const pick = useCallback((stopId: string) => {
    setSelected(stopId)
    document.getElementById('s-' + stopId)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
  }, [])
  const show = (stopId: string) => { setSelected(stopId); setFocus({ stopId }) }

  if (!trip) return <main className="narrow"><a href="#/">← 全部行程</a><p role="status">{offline || '正在读取…'}</p></main>

  const move = (stopId: string, dayId: string, before: string | null) => {
    if (stopId === before) return
    const days = trip.days.map(d => {
      const ids = d.stops.map(s => s.stop.id).filter(x => x !== stopId)
      if (d.id === dayId) ids.splice(before ? ids.indexOf(before) : ids.length, 0, stopId)
      return { dayId: d.id, stopIds: ids }
    })
    const same = trip.days.every((d, i) => d.stops.map(s => s.stop.id).join() === days[i].stopIds.join())
    if (!same) edit({ type: 'reorder', days })
  }
  const remove = ({ stop }: StopView) => edit({ type: 'deleteStop', stopId: stop.id }, {
    text: `已删除「${stop.name}」`, undo: () => edit({ type: 'restoreStop', stop }, { text: `已恢复「${stop.name}」` }),
  })
  const pending = trip.legs.filter(l => !l.text && l.measurable).length
  const editingStop = allStops.find(s => s.stop.id === editing)
  const addingDay = trip.days.find(d => d.id === addingTo)

  return (
    <div className="trip">
      <header className="top">
        <a href="#/">← 全部行程</a>
        <div className="title"><h1>{trip.name}</h1><span>{trip.route}</span></div>
        <label>出发日期 <input type="date" value={trip.startDate ?? ''}
          onChange={e => e.target.value && edit({ type: 'setStartDate', date: e.target.value })} /></label>
        <span role="status" className="soft">{saving ? '正在保存…' : '已保存到手机'}</span>
      </header>
      {offline && <p role="alert" className="offline">{offline}<button onClick={() => load(false)}>重试</button></p>}
      <div className="cols">
        <section className="plan" aria-label="每日安排">
          <Findings trip={trip} onShow={f => f.stopId ? (show(f.stopId), pick(f.stopId)) : f.dayId && document.getElementById('d-' + f.dayId)?.scrollIntoView({ behavior: 'smooth' })} />
          {pending > 0 && (
            <p className="soft row">{pending} 段路线还没核对{trip.canMeasure
              ? <button onClick={() => edit({ type: 'measure' }, { text: '正在核对，算好会自动出现' })}>现在核对</button>
              : '（要先在手机设置里填高德 Web 服务 Key）'}</p>
          )}
          {trip.days.map(d => (
            <Day key={d.id} day={d} only={trip.days.length === 1} legInto={legInto} modes={trip.modes} selected={selected}
              onMove={move} onShow={show} onEdit={setEditing} onGuide={setGuideFor} onDelete={remove} onAdd={() => setAddingTo(d.id)}
              onFocusDay={() => setFocus({ dayId: d.id })}
              onMode={(leg, mode) => edit({ type: 'setMode', legId: leg.id, mode })}
              onDeleteDay={() => {
                if (!d.stops.length || confirm(`删除第 ${d.index} 天？\n当天的 ${d.stops.length} 个地点会一起删掉，后面的天往前接。不能撤销。`))
                  edit({ type: 'deleteDay', dayId: d.id }, { text: `已删除第 ${d.index} 天` })
              }} />
          ))}
          <button className="wide" onClick={() => edit({ type: 'addDay' }, { text: '已加一天' })}>＋ 再加一天</button>
        </section>
        <MapPane trip={trip} focus={focus} selected={selected} onPick={pick} />
      </div>
      {guideFor && trip.days.flatMap(d => d.stops).find(s => s.stop.id === guideFor) && <GuideDialog tripId={id} view={trip.days.flatMap(d => d.stops).find(s => s.stop.id === guideFor)!} onClose={() => setGuideFor(undefined)} />}
      {editingStop && <EditStopDialog key={editing} view={editingStop} trip={trip} edit={edit} onClose={() => setEditing(undefined)} />}
      {addingDay && <AddStopDialog key={addingTo} day={addingDay} city={addingDay.city ?? trip.city ?? ''} edit={edit} onClose={() => setAddingTo(undefined)} />}
      <div className="toast" role="status" hidden={!toast}>
        {toast?.text}{toast?.undo && <button onClick={() => { const u = toast.undo!; setToast(undefined); u() }}>撤销</button>}
      </div>
    </div>
  )
}

/** kotlinx.serialization 用 type 区分改动种类，和地点类型同名，所以地点类型在线上叫 stayType。 */
function wire(op: EditOp): object {
  if (!('type_' in op)) return op
  const { type_, ...rest } = op
  return { ...rest, stayType: type_ }
}

function Findings({ trip, onShow }: { trip: TripView; onShow: (f: TripView['findings'][number]) => void }) {
  const list = trip.findings.filter(f => f.level !== 'Green')
  if (!list.length) return <p className="soft">✓ 行程检查没发现问题</p>
  const red = list.filter(f => f.level === 'Red').length
  return (
    <details className="findings">
      <summary>行程检查：{red > 0 && `${red} 个要改，`}{list.length - red} 个提醒</summary>
      <ul>{list.map((f, i) => (
        <li key={i} className={f.level}><button className="plain" onClick={() => onShow(f)}>{f.level === 'Red' ? '要改' : '提醒'} · {f.message}</button></li>
      ))}</ul>
    </details>
  )
}

const DRAG = 'application/x-tripreel-stop'

function Day(p: {
  day: DayView; only: boolean; legInto: Map<string, LegView>; modes: Record<string, string>; selected?: string
  onMove: (stopId: string, dayId: string, before: string | null) => void
  onShow: (id: string) => void; onGuide: (id: string) => void; onEdit: (id: string) => void; onDelete: (s: StopView) => void
  onAdd: () => void; onFocusDay: () => void; onDeleteDay: () => void; onMode: (leg: LegView, mode: string) => void
}) {
  const { day } = p
  const [over, setOver] = useState<string | null>() // undefined 没在拖，null 当天末尾
  const target = (before: string | null) => ({
    onDragOver: (e: DragEvent) => {
      if (!e.dataTransfer.types.includes(DRAG)) return
      e.preventDefault(); e.stopPropagation(); setOver(before)
    },
    onDrop: (e: DragEvent) => {
      e.preventDefault(); e.stopPropagation(); setOver(undefined)
      p.onMove(e.dataTransfer.getData(DRAG), day.id, before)
    },
  })
  return (
    <section className="day" id={'d-' + day.id} {...target(null)}
      onDragLeave={e => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setOver(undefined) }}>
      <header>
        <button className="plain dayname" title="在地图上看这一天" onClick={p.onFocusDay}>
          <i style={{ background: dayColor(day.index) }} />第 {day.index} 天
        </button>
        <span className="soft">{[day.date?.slice(5), day.title, day.city, day.weather].filter(Boolean).join(' · ')}</span>
        <button onClick={p.onAdd}>＋ 加地点</button>
        {!p.only && <button className="plain danger" title="删除这天" aria-label="删除这天" onClick={p.onDeleteDay}>－</button>}
      </header>
      <ol>
        {day.stops.map((s, i) => {
          const leg = p.legInto.get(s.stop.id)
          const { id, name, startMinutes, endMinutes, notes, ticketYuan } = s.stop
          const after = day.stops[i + 2]?.stop.id ?? null
          return (
            <li key={id} {...target(id)} className={over === id ? 'over' : ''}>
              {leg && (
                <div className="leg">
                  <select aria-label={`到「${name}」的交通方式`} value={leg.mode} onChange={e => p.onMode(leg, e.target.value)}>
                    {Object.entries(p.modes).map(([k, label]) => <option key={k} value={k}>{label}</option>)}
                  </select>
                  {leg.text ? (leg.estimated ? '约 ' : '') + leg.text : leg.measurable ? '路线待核对' : '有地点没定位，算不了'}
                </div>
              )}
              <div id={'s-' + id} className={'stop' + (p.selected === id ? ' selected' : '')} draggable
                onDragStart={e => { e.dataTransfer.setData(DRAG, id); e.dataTransfer.effectAllowed = 'move' }}>
                <span className="grip" aria-hidden>⠿</span>
                <button className="plain main" onClick={() => p.onShow(id)}>
                  <strong>{i + 1}. {name}</strong>
                  <span className="soft">
                    {[STAY[s.stop.type], startMinutes != null && clock(startMinutes) + (endMinutes != null ? `–${clock(endMinutes)}` : ''), ticketYuan != null && `¥${ticketYuan}`].filter(Boolean).join(' · ')}
                  </span>
                  {notes && <span className="soft notes">{notes}</span>}
                  {!s.at ? <span className="error">还没定位</span> : s.suspect && <span className="error">位置待确认</span>}
                </button>
                <span className="tools">
                  <button className="plain" aria-label={`上移「${name}」`} disabled={i === 0} onClick={() => p.onMove(id, day.id, day.stops[i - 1].stop.id)}>↑</button>
                  <button className="plain" aria-label={`下移「${name}」`} disabled={i === day.stops.length - 1} onClick={() => p.onMove(id, day.id, after)}>↓</button>
                  <button className="plain" onClick={() => p.onGuide(id)}>攻略</button>
                  <button className="plain" onClick={() => p.onEdit(id)}>编辑</button>
                  <button className="plain danger" onClick={() => p.onDelete(s)}>删除</button>
                </span>
              </div>
            </li>
          )
        })}
      </ol>
      <div className={'end' + (over === null ? ' over' : '')}>{!day.stops.length && '这天还空着，可以把地点拖进来'}</div>
    </section>
  )
}
