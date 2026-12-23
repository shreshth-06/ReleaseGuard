import { parseDefects } from './defects.ts';
import { createShop } from './shop.ts';

function required(name: string): string {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is not set`);
  return value;
}

function wholeNumber(name: string, fallback: number, max: number): number {
  const value = Number(process.env[name] || fallback);
  if (!Number.isInteger(value) || value < 0 || value > max) throw new Error(`${name} must be a whole number up to ${max}`);
  return value;
}

const defects = parseDefects(process.env.BUGGYSHOP_DEFECTS ?? '');
const port = wholeNumber('PORT', 3001, 65_535);
const shop = createShop({
  defects,
  delayMs: wholeNumber('BUGGYSHOP_DELAY_MS', 20_000, 120_000),
  seed: wholeNumber('BUGGYSHOP_SEED', 8, 2 ** 31),
  account: { email: required('RG_QA_EMAIL'), password: required('RG_QA_PASSWORD') },
});
shop.listen(port, () => console.log(`BuggyShop on port ${port}. Active defects: ${[...defects].join(', ') || 'none'}`));
for (const signal of ['SIGTERM', 'SIGINT'] as const) {
  process.on(signal, () => {
    shop.close(() => process.exit(0));
    shop.closeAllConnections();
  });
}
