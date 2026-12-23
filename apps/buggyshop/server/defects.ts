import { readFileSync } from 'node:fs';

export interface Defect {
  id: string;
  title: string;
  feature: string;
  route: string;
  component: string;
  symptom: string;
  enabledByDefault: boolean;
  knownTest: string;
  failsAt: string;
  intermittent: boolean;
}

export const registry: Defect[] = JSON.parse(readFileSync(new URL('../defects.json', import.meta.url), 'utf8'));

export function parseDefects(value: string): Set<string> {
  const ids = value.split(',').map((id) => id.trim()).filter((id) => id !== '' && id !== 'none');
  const unknown = ids.filter((id) => !registry.some((defect) => defect.id === id));
  if (unknown.length > 0) throw new Error(`Unknown defect in BUGGYSHOP_DEFECTS: ${unknown.join(', ')}`);
  return new Set(ids);
}

export function* slowSequence(seed: number): Generator<boolean, never> {
  let state = seed >>> 0;
  for (;;) {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    yield ((t ^ (t >>> 14)) >>> 0) / 2 ** 32 < 0.4;
  }
}
