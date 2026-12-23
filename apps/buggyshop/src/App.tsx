import { useEffect } from 'react';
import { Link, NavLink, Navigate, Route, Routes, useLocation } from 'react-router';
import { api, type Start } from './api.ts';
import { AccountPage } from './pages/AccountPage.tsx';
import { CartPage } from './pages/CartPage.tsx';
import { CheckoutPage } from './pages/CheckoutPage.tsx';
import { ProductPage } from './pages/ProductPage.tsx';
import { ProductsPage } from './pages/ProductsPage.tsx';
import { ShopProvider, useShop } from './shop-context.tsx';

const titles: Record<string, string> = {
  '/login': 'Sign in',
  '/register': 'Create account',
  '/products': 'Products',
  '/cart': 'Cart',
  '/checkout': 'Checkout',
};

function Header() {
  const { email, setEmail, cart } = useShop();
  const count = cart.items.reduce((sum, item) => sum + item.quantity, 0);
  const signOut = () => api('DELETE', '/api/session').then(() => setEmail(null), () => undefined);
  return (
    <header>
      <Link to="/products" className="brand">
        BuggyShop
      </Link>
      <nav aria-label="Main">
        <NavLink to="/products">Products</NavLink>
        <NavLink to="/cart">Cart</NavLink>
        <span data-testid="cart-count" className="count">
          {count} {count === 1 ? 'item' : 'items'}
        </span>
      </nav>
      <div className="account">
        {email ? (
          <>
            <span data-testid="signed-in-as">{email}</span>
            <button type="button" className="plain" onClick={signOut}>
              Sign out
            </button>
          </>
        ) : (
          <>
            <NavLink to="/login">Sign in</NavLink>
            <NavLink to="/register">Create account</NavLink>
          </>
        )}
      </div>
    </header>
  );
}

export function App({ start }: { start: Start }) {
  const { pathname } = useLocation();
  useEffect(() => {
    document.title = `${titles[pathname] ?? 'Shop'} | BuggyShop Demo Store`;
  }, [pathname]);
  return (
    <ShopProvider start={start}>
      <Header />
      <main>
        <Routes>
          <Route path="/" element={<Navigate to="/products" replace />} />
          <Route path="/login" element={<AccountPage key="login" mode="login" />} />
          <Route path="/register" element={<AccountPage key="register" mode="register" />} />
          <Route path="/products" element={<ProductsPage />} />
          <Route path="/products/:id" element={<ProductPage />} />
          <Route path="/cart" element={<CartPage />} />
          <Route path="/checkout" element={<CheckoutPage />} />
          <Route path="*" element={<h1>Page not found</h1>} />
        </Routes>
      </main>
      <footer>Demo shop for testing. Nothing is sold and no payment is taken.</footer>
    </ShopProvider>
  );
}
