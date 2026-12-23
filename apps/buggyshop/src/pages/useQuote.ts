import { useEffect, useState } from 'react';
import { api, type Quote } from '../api.ts';
import type { Cart } from '../shop-context.tsx';

export function useQuote(cart: Cart) {
  const [quote, setQuote] = useState<Quote | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let current = true;
    setError('');
    api<Quote>('POST', '/api/quote', cart).then(
      (priced) => current && setQuote(priced),
      (problem: Error) => current && setError(problem.message),
    );
    return () => {
      current = false;
    };
  }, [cart]);
  return { quote, error };
}
