import { useEffect, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router';
import { api, money, type Product } from '../api.ts';
import { ProductPicture } from '../ProductPicture.tsx';
import { useAddToCart } from './useAddToCart.ts';

interface Results {
  products: Product[];
  total: number;
  page: number;
  pages: number;
}

export function ProductsPage() {
  const [params, setParams] = useSearchParams();
  const [results, setResults] = useState<Results | null>(null);
  const [error, setError] = useState('');
  const { add, added } = useAddToCart();
  const query = params.get('q') ?? '';
  const page = params.get('page') ?? '1';

  useEffect(() => {
    let current = true;
    setError('');
    api<Results>('GET', `/api/products?${new URLSearchParams({ q: query, page })}`).then(
      (found) => current && setResults(found),
      (problem: Error) => current && setError(problem.message),
    );
    return () => {
      current = false;
    };
  }, [query, page]);

  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setParams({ q: String(new FormData(event.currentTarget).get('q') ?? '').trim() });
  }
  const go = (next: number) => setParams({ q: query, page: String(next) });

  return (
    <>
      <h1>Products</h1>
      <form role="search" className="search" onSubmit={search}>
        <label htmlFor="q">Search products</label>
        <input id="q" name="q" type="search" defaultValue={query} key={query} placeholder="Try mug or lamp" />
        <button type="submit">Search</button>
      </form>
      <p role="status" className="status">
        {added}
      </p>
      {error && <p role="alert">{error}</p>}
      {results && (
        <>
          <p data-testid="result-count">
            {results.total} {results.total === 1 ? 'product' : 'products'}
          </p>
          <ul className="grid" aria-label="Product list">
            {results.products.map((product) => (
              <li key={product.id} className="card">
                <ProductPicture id={product.id} />
                <h2>
                  <Link to={`/products/${product.id}`}>{product.name}</Link>
                </h2>
                <p className="category">{product.category}</p>
                <p className="price">{money(product.priceCents)}</p>
                <button type="button" onClick={() => add(product)}>
                  Add {product.name} to cart
                </button>
              </li>
            ))}
          </ul>
          {results.total === 0 && <p>No products match your search.</p>}
          {results.pages > 1 && (
            <nav aria-label="Pages" className="pages">
              <button type="button" disabled={results.page === 1} onClick={() => go(results.page - 1)}>
                Previous page
              </button>
              <span data-testid="page-number">
                Page {results.page} of {results.pages}
              </span>
              <button type="button" disabled={results.page === results.pages} onClick={() => go(results.page + 1)}>
                Next page
              </button>
            </nav>
          )}
        </>
      )}
    </>
  );
}
