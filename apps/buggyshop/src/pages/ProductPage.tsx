import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import { api, money, type Product } from '../api.ts';
import { ProductPicture } from '../ProductPicture.tsx';
import { useAddToCart } from './useAddToCart.ts';

export function ProductPage() {
  const { id = '' } = useParams();
  const [product, setProduct] = useState<Product | null>(null);
  const [stock, setStock] = useState('Checking stock…');
  const [error, setError] = useState('');
  const { add, added } = useAddToCart();

  useEffect(() => {
    let current = true;
    const path = `/api/products/${encodeURIComponent(id)}`;
    api<Product>('GET', path).then(
      (found) => {
        if (!current) return;
        setProduct(found);
        document.title = `${found.name} | BuggyShop Demo Store`;
        api('GET', `${path}/stock`).then(
          () => current && setStock('In stock'),
          () => current && setStock('Stock could not be checked'),
        );
      },
      (problem: Error) => current && setError(problem.message),
    );
    return () => {
      current = false;
    };
  }, [id]);

  return (
    <>
      <h1>{product?.name ?? 'Product'}</h1>
      {error && <p role="alert">{error}</p>}
      {product && (
        <section className="card detail" aria-label="Product details">
          <ProductPicture id={product.id} />
          <p>{product.description}</p>
          <p className="price">{money(product.priceCents)}</p>
          <p data-testid="stock">{stock}</p>
          <button type="button" onClick={() => add(product)}>
            Add {product.name} to cart
          </button>
          <p role="status" className="status">
            {added}
          </p>
        </section>
      )}
      <p>
        <Link to="/products">Back to all products</Link>
      </p>
    </>
  );
}
