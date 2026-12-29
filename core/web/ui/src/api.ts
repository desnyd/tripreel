export type StayType = 'Attraction' | 'Restaurant' | 'Hotel' | 'TransitHub' | 'Rest' | 'Shopping' | 'Other'
export const STAY: Record<StayType, string> = {
  Attraction: '景点', Restaurant: '餐饮', Hotel: '住宿', TransitHub: '交通枢纽', Rest: '休整', Shopping: '购物', Other: '其他',
}
export type LngLat = [number, number]

export interface TripSummary { id: string; name: string; route: string; startDate: string | null; days: number }
/** 手机省略空值，所以可选字段可能不存在。 */
export interface Stop {
  id: string; dayId: string; order: number; name: string; type: StayType
  coord?: { lat: number; lng: number }; startMinutes?: number; endMinutes?: number
  ticketYuan?: number; notes?: string; openTime?: string; matchedName?: string; intro?: string
}
export interface StopView { stop: Stop; suspect: boolean; at: LngLat | null }
export interface DayView { id: string; index: number; date: string | null; title: string | null; city: string | null; weather: string | null; stops: StopView[] }
export interface LegView { id: string; from: string; to: string; mode: string; text: string | null; estimated: boolean; measurable: boolean; path: LngLat[] }
export interface Finding { level: 'Red' | 'Yellow' | 'Green'; message: string; dayId?: string; stopId?: string }
export interface TripView {
  version: string; name: string; route: string; startDate: string | null; city: string | null
  days: DayView[]; legs: LegView[]; findings: Finding[]; modes: Record<string, string>; canMeasure: boolean
}
export interface Place { id: string; name: string; address: string; coord: { lat: number; lng: number }; type: StayType; openTime: string | null }
export interface Guide { known: boolean; intro: string; highlights: string[]; route: string[]; duration: string; bestTime: string; tips: string[] }
export interface MapKey { key: string; securityCode: string }

export type EditOp =
  | { type: 'reorder'; days: { dayId: string; stopIds: string[] }[] }
  | { type: 'saveStop'; stopId: string; dayId: string; name: string; type_: StayType; startMinutes: number | null; endMinutes: number | null; ticketYuan: number | null; notes: string | null }
  | { type: 'locate'; stopId: string; place: Place | null }
  | { type: 'addStop'; dayId: string; name: string; type_: StayType; startMinutes: number | null; place: Place | null }
  | { type: 'deleteStop'; stopId: string }
  | { type: 'restoreStop'; stop: Stop }
  | { type: 'setMode'; legId: string; mode: string }
  | { type: 'addDay' }
  | { type: 'deleteDay'; dayId: string }
  | { type: 'setStartDate'; date: string }
  | { type: 'measure' }

/** status 0 = 手机没有回应。 */
export class ApiFail extends Error {
  constructor(readonly status: number, message: string) { super(message) }
}

export interface Reply<T> { status: number; body: T; tag: string | null }

export async function call<T>(path: string, post?: unknown): Promise<Reply<T>> {
  let res: Response
  try {
    res = await fetch('/api/v1' + path, {
      signal: AbortSignal.timeout(path.endsWith('/guide') ? 120_000 : 20_000),
      ...(post === undefined ? {} : { method: 'POST', body: JSON.stringify(post) }),
    })
  } catch {
    throw new ApiFail(0, '手机已断开。请确认手机和电脑在同一个 WiFi，并在 App 里重新打开「在电脑上看」')
  }
  const body = res.status === 204 ? null : await res.json().catch(() => null)
  if (!res.ok) throw new ApiFail(res.status, body?.error ?? '手机没有正常回应，请再试一次')
  return { status: res.status, body: body as T, tag: res.headers.get('ETag') }
}
