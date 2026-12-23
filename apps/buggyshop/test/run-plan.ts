import type { Browser, Locator, Page } from 'playwright';

interface PlanLocator {
  strategy: 'ROLE' | 'LABEL' | 'PLACEHOLDER' | 'TEXT' | 'TEST_ID';
  value: string;
  exact: boolean;
  role?: string;
}
interface Step {
  stepKey: string;
  timeoutSeconds: number;
  action: string;
  locator?: PlanLocator;
  relativePath?: string;
  literal?: string;
  valueRef?: string;
  option?: { by: 'VALUE' | 'LABEL'; value: string };
  expectedText?: string;
  matchMode?: 'EXACT' | 'CONTAINS';
  expectedValue?: string;
  expectedPath?: string;
  expectedCount?: number;
}
export interface Plan {
  title: string;
  steps: Step[];
  expectedAssertions: Step[];
}
export type Outcome = { passed: true } | { passed: false; stepKey: string; reason: string };

function find(page: Page, { strategy, value, exact, role }: PlanLocator): Locator {
  switch (strategy) {
    case 'ROLE':
      return page.getByRole(role as Parameters<Page['getByRole']>[0], { name: value, exact });
    case 'LABEL':
      return page.getByLabel(value, { exact });
    case 'PLACEHOLDER':
      return page.getByPlaceholder(value, { exact });
    case 'TEXT':
      return page.getByText(value, { exact });
    case 'TEST_ID':
      return page.getByTestId(value);
  }
}

async function until<T>(timeout: number, read: () => Promise<T>, accept: (value: T) => boolean, expected: string) {
  const end = Date.now() + timeout;
  for (;;) {
    const value = await read();
    if (accept(value)) return;
    if (Date.now() > end) throw new Error(`expected ${expected}, got ${JSON.stringify(value)}`);
    await new Promise((resolve) => setTimeout(resolve, 50));
  }
}

async function run(page: Page, baseUrl: string, step: Step, data: Record<string, string>) {
  const timeout = step.timeoutSeconds * 1000;
  const target = step.locator && find(page, step.locator);
  if (step.action === 'NAVIGATE') return void (await page.goto(baseUrl + step.relativePath, { timeout }));
  if (step.action === 'SCREENSHOT') return void (await page.screenshot({ timeout }));
  if (step.action === 'ASSERT_URL_PATH') {
    return until(timeout, async () => new URL(page.url()).pathname, (path) => path === step.expectedPath, step.expectedPath!);
  }
  if (!target) throw new Error(`${step.action} needs a locator`);
  switch (step.action) {
    case 'CLICK':
      return target.click({ timeout });
    case 'CHECK':
      return target.check({ timeout });
    case 'UNCHECK':
      return target.uncheck({ timeout });
    case 'FILL': {
      const value = step.valueRef ? data[step.valueRef] : step.literal;
      if (value === undefined) throw new Error(`no test data for ${step.valueRef}`);
      return target.fill(value, { timeout });
    }
    case 'SELECT_OPTION': {
      const { by, value } = step.option!;
      return void (await target.selectOption(by === 'VALUE' ? { value } : { label: value }, { timeout }));
    }
    case 'WAIT_FOR_VISIBLE':
    case 'ASSERT_VISIBLE':
      return target.waitFor({ state: 'visible', timeout });
    case 'ASSERT_TEXT':
      return until(
        timeout,
        async () => ((await target.textContent({ timeout })) ?? '').trim(),
        (text) => (step.matchMode === 'EXACT' ? text === step.expectedText : text.includes(step.expectedText!)),
        JSON.stringify(step.expectedText),
      );
    case 'ASSERT_VALUE':
      return until(timeout, () => target.inputValue({ timeout }), (value) => value === step.expectedValue, step.expectedValue!);
    case 'ASSERT_COUNT':
      return until(timeout, () => target.count(), (count) => count === step.expectedCount, String(step.expectedCount));
    default:
      throw new Error(`unknown action ${step.action}`);
  }
}

export async function runPlan(browser: Browser, baseUrl: string, plan: Plan, data: Record<string, string>): Promise<Outcome> {
  const context = await browser.newContext();
  try {
    const page = await context.newPage();
    for (const step of [...plan.steps, ...plan.expectedAssertions]) {
      try {
        await run(page, baseUrl, step, data);
      } catch (error) {
        return { passed: false, stepKey: step.stepKey, reason: String((error as Error).message).split('\n')[0]! };
      }
    }
    return { passed: true };
  } finally {
    await context.close();
  }
}
