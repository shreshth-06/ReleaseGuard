import { useState } from 'react';
import type { Product } from '../api.ts';
import { useShop } from '../shop-context.tsx';

export function useAddToCart() {
  const { setCart } = useShop();
  const [added, setAdded] = useState('');
  function add(product: Product) {
    setCart((cart) => {
      const known = cart.items.some((item) => item.id === product.id);
      const items = known
        ? cart.items.map((item) => (item.id === product.id ? { ...item, quantity: Math.min(10, item.quantity + 1) } : item))
        : [...cart.items, { id: product.id, quantity: 1 }];
      return { ...cart, items };
    });
    setAdded(`${product.name} added to cart.`);
  }
  return { add, added };
}
