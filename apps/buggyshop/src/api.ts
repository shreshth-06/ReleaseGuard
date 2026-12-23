export interface Start {
  email: string | null;
  keepCart: boolean;
}
export interface Product {
  id: string;
  name: string;
  category: string;
  priceCents: number;
  description: string;
}
export interface Quote {
  lines: { id: string; name: string; quantity: number; unitCents: number; lineCents: number }[];
  coupon: string | null;
  subtotalCents: number;
  discountCents: number;
  totalCents: number;
}

export class ApiError extends Error {
  readonly field: string | undefined;
  constructor(message: string, field?: string) {
    super(message);
    this.field = field;
  }
}

export async function api<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  let data: { message?: string; field?: string };
  try {
    response = await fetch(path, {
      method,
      ...(body === undefined ? {} : { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
    });
    data = await response.json();
  } catch {
    throw new ApiError('The shop could not be reached. Try again.');
  }
  if (!response.ok) throw new ApiError(data.message ?? 'Something went wrong.', data.field);
  return data as T;
}

export const money = (paise: number) =>
  (paise / 100).toLocaleString('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: paise % 100 === 0 ? 0 : 2 });
