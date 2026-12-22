// Feature flag of the engineer workspace. /engineer shows «Мониторинг ТСН» (Cobalt) unless the build sets
// VITE_ENGINEER_UI=classic; the previous screen always stays reachable at /engineer/classic.
export const ENGINEER_UI: 'cobalt' | 'classic' = import.meta.env.VITE_ENGINEER_UI === 'classic' ? 'classic' : 'cobalt';
export const CLASSIC_ENGINEER_PATH = '/engineer/classic';
