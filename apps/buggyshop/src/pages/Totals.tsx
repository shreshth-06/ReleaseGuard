import { money, type Quote } from '../api.ts';

export function Totals({ quote }: { quote: Quote }) {
  return (
    <dl className="totals">
      <dt>Subtotal</dt>
      <dd data-testid="subtotal">{money(quote.subtotalCents)}</dd>
      {quote.coupon && (
        <>
          <dt>Discount ({quote.coupon})</dt>
          <dd data-testid="discount">-{money(quote.discountCents)}</dd>
        </>
      )}
      <dt>Total</dt>
      <dd data-testid="total">{money(quote.totalCents)}</dd>
    </dl>
  );
}
