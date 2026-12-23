import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import type { Start } from './api.ts';

export interface Cart {
  items: { id: string; quantity: number }[];
  coupon: string | null;
}
interface Shop {
  email: string | null;
  setEmail: (email: string | null) => void;
  cart: Cart;
  setCart: (change: (cart: Cart) => Cart) => void;
}

export const emptyCart: Cart = { items: [], coupon: null };
const KEY = 'buggyshop-cart';

function savedCart(): Cart {
  try {
    const cart = JSON.parse(localStorage.getItem(KEY) ?? 'null') as Cart | null;
    return Array.isArray(cart?.items) ? cart : emptyCart;
  } catch {
    return emptyCart;
  }
}

const ShopContext = createContext<Shop | null>(null);

export function ShopProvider({ start, children }: { start: Start; children: ReactNode }) {
  const [email, setEmail] = useState(start.email);
  const [cart, setCart] = useState<Cart>(() => (start.keepCart ? savedCart() : emptyCart));
  useEffect(() => {
    if (start.keepCart) localStorage.setItem(KEY, JSON.stringify(cart));
    else localStorage.removeItem(KEY);
  }, [cart, start.keepCart]);
  const value = useMemo(() => ({ email, setEmail, cart, setCart }), [email, cart]);
  return <ShopContext value={value}>{children}</ShopContext>;
}

export function useShop(): Shop {
  const shop = useContext(ShopContext);
  if (!shop) throw new Error('useShop needs ShopProvider');
  return shop;
}
