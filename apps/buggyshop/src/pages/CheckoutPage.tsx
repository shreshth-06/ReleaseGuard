import { useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { api, money, type ApiError } from '../api.ts';
import { emptyCart, useShop } from '../shop-context.tsx';
import { Totals } from './Totals.tsx';
import { useQuote } from './useQuote.ts';

interface Order {
  orderNumber: string;
  totalCents: number;
  giftWrap: boolean;
}

export function CheckoutPage() {
  const { email, cart, setCart } = useShop();
  const { quote, error: quoteError } = useQuote(cart);
  const [order, setOrder] = useState<Order | null>(null);
  const [error, setError] = useState<ApiError | null>(null);

  async function placeOrder(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setError(null);
    try {
      const placed = await api<Order>('POST', '/api/orders', {
        ...cart,
        name: form.get('name'),
        address: form.get('address'),
        giftWrap: form.get('giftWrap') === 'on',
      });
      setOrder(placed);
      setCart(() => emptyCart);
    } catch (problem) {
      setError(problem as ApiError);
    }
  }

  if (order) {
    return (
      <>
        <h1>Order placed</h1>
        <p>
          Your order number is <strong data-testid="order-number">{order.orderNumber}</strong>.
        </p>
        <p>
          Total: <strong data-testid="order-total">{money(order.totalCents)}</strong>
        </p>
        <p data-testid="order-gift-wrap">{order.giftWrap ? 'Gift wrapped' : 'Not gift wrapped'}</p>
        <Link to="/products">Continue shopping</Link>
      </>
    );
  }
  if (!email) {
    return (
      <>
        <h1>Checkout</h1>
        <p>
          <Link to="/login">Sign in to check out</Link>
        </p>
      </>
    );
  }
  return (
    <>
      <h1>Checkout</h1>
      {quoteError && <p role="alert">{quoteError}</p>}
      <div className="summary">
        <form onSubmit={placeOrder} noValidate>
          <label htmlFor="name">Full name</label>
          <input id="name" name="name" autoComplete="name" aria-invalid={error?.field === 'name'} />
          <label htmlFor="address">Delivery address</label>
          <textarea id="address" name="address" rows={3} aria-invalid={error?.field === 'address'} />
          <label className="check">
            <input type="checkbox" name="giftWrap" /> Gift wrap
          </label>
          {error?.message && <p role="alert">{error.message}</p>}
          <button type="submit">Place order</button>
        </form>
        {quote && <Totals quote={quote} />}
      </div>
    </>
  );
}
