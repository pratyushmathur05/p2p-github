import { Link, Outlet, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';

export function Layout() {
  const { user, logout } = useAuth();
  const navigate = useNavigate();

  const handleLogout = () => {
    logout();
    navigate('/login');
  };

  return (
    <div className="app-shell">
      <header className="topbar">
        <div className="topbar-inner">
          <div className="nav-left">
            <Link to="/" className="brand">
              PeerForge
            </Link>
            <nav className="nav-links">
              <Link to="/">Repositories</Link>
              <Link to="/p2p">P2P Status</Link>
            </nav>
          </div>
          {user && (
            <div className="nav-right">
              <span className="user-badge">
                {user.username} ({user.role})
              </span>
              <button type="button" className="btn-secondary" onClick={handleLogout}>
                Logout
              </button>
            </div>
          )}
        </div>
      </header>
      <main className="container">
        <Outlet />
      </main>
    </div>
  );
}
