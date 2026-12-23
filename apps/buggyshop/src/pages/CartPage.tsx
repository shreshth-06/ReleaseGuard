import { useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { api, money, type ApiError, type Quote } from '../api.ts';
import { ProductPicture } from '../ProductPicture.tsx';
import { useShop } from '../shop-context.tsx';
import { Totals } from './Totals.tsx';
import { useQuote } from './useQuote.ts';

const quantities = Array.from({ length: 10 }, (_, index) => index + 1);

export function CartPage() {
  const { cart, setCart } = useShop();
  const { quote, error } = useQuote(cart);
  const [couponError, setCouponError] = useState('');

  const setQuantity = (id: string, quantity: number) =>
    setCart((now) => ({ ...now, items: now.items.map((item) => (item.id === id ? { id, quantity } : item)) }));
  const remove = (id: string) =>
    setCart((now) => {
      const items = now.items.filter((item) => item.id !== id);
      return { items, coupon: items.length === 0 ? null : now.coupon };
    });

  async function applyCoupon(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const coupon = String(new FormData(event.currentTarget).get('coupon') ?? '').trim();
    setCouponError('');
    if (coupon === '') return setCouponError('Enter a coupon code.');
    try {
      const priced = await api<Quote>('POST', '/api/quote', { ...cart, coupon });
      setCart((now) => ({ ...now, coupon: priced.coupon }));
    } catch (problem) {
      setCouponError((problem as ApiError).message);
    }
  }

  if (cart.items.length === 0) {
    return (
      <>
        <h1>Cart</h1>
        <p data-testid="cart-empty">Your cart has no items.</p>
        <p>
          <Link to="/products">Browse products</Link>
        </p>
      </>
    );
  }
  return (
    <>
      <h1>Cart</h1>
      {error && <p role="alert">{error}</p>}
      {quote && (
        <>
          <table>
            <thead>
              <tr>
                <th scope="col">Product</th>
                <th scope="col">Price</th>
                <th scope="col">Quantity</th>
                <th scope="col">Line total</th>
                <th scope="col">Remove</th>
              </tr>
            </thead>
            <tbody>
              {quote.lines.map((line) => (
                <tr key={line.id}>
                  <th scope="row">
                    <ProductPicture id={line.id} />
                    {line.name}
                  </th>
                  <td>{money(line.unitCents)}</td>
                  <td>
                    <select
                      aria-label={`Quantity for ${line.name}`}
                      value={cart.items.find((item) => item.id === line.id)?.quantity ?? line.quantity}
                      onChange={(event) => setQuantity(line.id, Number(event.target.value))}
                    >
                      {quantities.map((quantity) => (
                        <option key={quantity}>{quantity}</option>
                      ))}
                    </select>
                  </td>
                  <td>{money(line.lineCents)}</td>
                  <td>
                    <button type="button" className="plain" onClick={() => remove(line.id)}>
                      Remove {line.name}
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <div className="summary">
            <form onSubmit={applyCoupon} noValidate>
              <label htmlFor="coupon">Coupon code</label>
              <input id="coupon" name="coupon" autoComplete="off" aria-invalid={couponError !== ''} />
              {couponError && <p role="alert">{couponError}</p>}
              <button type="submit">Apply coupon</button>
            </form>
            <Totals quote={quote} />
          </div>
          <Link to="/checkout" className="button">
            Go to checkout
          </Link>
        </>
      )}
    </>
  );
}
