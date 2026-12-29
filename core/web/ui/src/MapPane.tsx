import { useEffect, useRef, useState } from 'react'
import { call, type LngLat, type MapKey, type TripView } from './api'

export type Focus = { stopId: string } | { dayId: string }

const COLORS = ['#b93815', '#1f6f8b', '#5b7f2b', '#8a4baf', '#a66a00', '#2f5fc4', '#b0366f']
export const dayColor = (index: number) => COLORS[(index - 1) % COLORS.length]

/** 只写用到的那几个。 */
interface AMapMap { add(o: object[]): void; remove(o: object[]): void; setFitView(o?: object[] | null, now?: boolean, pad?: number[], maxZoom?: number): void; setZoomAndCenter(z: number, c: LngLat): void; getZoom(): number; destroy(): void }
interface AMapApi {
  Map: new (el: HTMLElement, o: object) => AMapMap
  Marker: new (o: object) => { on(e: string, f: () => void): void }
  Polyline: new (o: object) => object
}
declare global { interface Window { AMap?: AMapApi; _AMapSecurityConfig?: { securityJsCode: string } } }

let loading: Promise<AMapApi> | undefined
function loadAMap({ key, securityCode }: MapKey): Promise<AMapApi> {
  return loading ??= new Promise<AMapApi>((resolve, reject) => {
    window._AMapSecurityConfig = { securityJsCode: securityCode }
    const s = document.createElement('script')
    s.src = 'https://webapi.amap.com/maps?v=2.0&key=' + encodeURIComponent(key)
    s.onload = () => window.AMap?.Map ? resolve(window.AMap) : reject(new Error())
    s.onerror = () => reject(new Error())
    document.head.append(s)
  }).catch(e => { loading = undefined; throw e })
}

export function MapPane({ trip, focus, selected, onPick }: { trip: TripView; focus?: Focus; selected?: string; onPick: (stopId: string) => void }) {
  const box = useRef<HTMLDivElement>(null)
  const map = useRef<AMapMap>(undefined)
  const byDay = useRef(new Map<string, object[]>())
  const fitted = useRef(false)
  const [state, setState] = useState<'loading' | 'nokey' | 'failed' | 'ready'>('loading')

  useEffect(() => {
    let gone = false
    call<MapKey | null>('/map-key').then(async ({ body }) => {
      if (!body) { setState('nokey'); return }
      const AMap = await loadAMap(body)
      if (gone) return
      map.current = new AMap.Map(box.current!, { zoom: 5, center: [105, 35] })
      setState('ready')
    }).catch(() => { if (!gone) setState('failed') })
    return () => { gone = true; map.current?.destroy(); map.current = undefined }
  }, [])

  useEffect(() => {
    const m = map.current, AMap = window.AMap
    if (state !== 'ready' || !m || !AMap) return
    const all: object[] = []
    byDay.current = new Map()
    const dayOf = new Map(trip.days.flatMap(d => d.stops.map(s => [s.stop.id, d] as const)))
    for (const d of trip.days) {
      const mine: object[] = []
      d.stops.forEach((s, i) => {
        if (!s.at) return
        const pin = document.createElement('div')
        pin.className = 'pin' + (s.stop.id === selected ? ' selected' : '')
        pin.style.background = dayColor(d.index)
        pin.textContent = String(i + 1)
        const marker = new AMap.Marker({ position: s.at, content: pin, anchor: 'center', title: s.stop.name, zIndex: s.stop.id === selected ? 200 : 100 })
        marker.on('click', () => onPick(s.stop.id))
        mine.push(marker)
      })
      byDay.current.set(d.id, mine)
      all.push(...mine)
    }
    for (const l of trip.legs) {
      const from = dayOf.get(l.from)?.stops.find(s => s.stop.id === l.from)?.at
      const day = dayOf.get(l.to)
      const to = day?.stops.find(s => s.stop.id === l.to)?.at
      if (!from || !to || !day) continue
      const real = l.path.length > 1 && !l.estimated
      all.push(new AMap.Polyline({ path: l.path.length > 1 ? l.path : [from, to], strokeColor: dayColor(day.index), strokeWeight: 5, strokeOpacity: 0.8, strokeStyle: real ? 'solid' : 'dashed', lineJoin: 'round' }))
    }
    m.add(all)
    if (!fitted.current && all.length) { m.setFitView(null, true); fitted.current = true }
    return () => { map.current?.remove(all) }
  }, [state, trip, selected, onPick])

  useEffect(() => {
    const m = map.current
    if (!m || !focus) return
    if ('dayId' in focus) {
      const list = byDay.current.get(focus.dayId)
      if (list?.length) m.setFitView(list, false, [60, 60, 60, 60], 15)
      return
    }
    const at = trip.days.flatMap(d => d.stops).find(s => s.stop.id === focus.stopId)?.at
    if (at) m.setZoomAndCenter(Math.max(m.getZoom(), 13), at)
    // 只在点了站或天时移动；行程刷新不能把用户正在看的位置拽走
  }, [focus])

  return (
    <section className="map" aria-label="地图">
      <div ref={box} className="mapbox" />
      {state !== 'ready' && (
        <div className="mapnote">
          {state === 'loading' && '正在加载地图…'}
          {state === 'failed' && '地图没加载出来。请检查电脑能不能上网，以及手机设置里的「电脑网页的地图 Key」。不影响排行程。'}
          {state === 'nokey' && <>
            <strong>还没有地图 Key</strong>
            <ol>
              <li>电脑打开 lbs.amap.com，登录后进「控制台 → 应用管理 → 我的应用」</li>
              <li>新建应用，点「添加 Key」，服务平台选「Web端(JS API)」</li>
              <li>把 Key 和安全密钥填到手机 App 的「设置 → 电脑网页的地图 Key」</li>
              <li>回来刷新这个页面</li>
            </ol>
            <span className="soft">不填也能排行程，只是看不到地图。</span>
          </>}
        </div>
      )}
    </section>
  )
}
