import { useEffect, useState } from "react";
import { api, ApiError, type Me } from "./api";
import Landing from "./views/Landing";
import Repos from "./views/Repos";
import Chat from "./views/Chat";

/** Hash routes keep the backend simple: #/ (repos) and #/chat/{id}. */
function useHashRoute(): string {
  const [hash, setHash] = useState(window.location.hash);
  useEffect(() => {
    const onChange = () => setHash(window.location.hash);
    window.addEventListener("hashchange", onChange);
    return () => window.removeEventListener("hashchange", onChange);
  }, []);
  return hash.replace(/^#/, "") || "/";
}

export default function App() {
  const route = useHashRoute();
  const [me, setMe] = useState<Me | null | undefined>(undefined); // undefined = loading
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api.me()
      .then(setMe)
      .catch((e) => {
        if (e instanceof ApiError && e.status === 401) setMe(null);
        else setError(e.message);
      });
  }, []);

  if (error) return <div className="center muted">Could not reach the server: {error}</div>;
  if (me === undefined) return <div className="center muted">Loading…</div>;
  if (me === null) return <Landing />;

  const logout = async () => {
    await api.logout().catch(() => undefined);
    setMe(null);
    window.location.hash = "";
  };

  const chatMatch = route.match(/^\/chat\/(\d+)$/);
  return (
    <div className="app">
      <header className="topbar">
        <a href="#/" className="brand">
          <span className="logo">R</span> RepoPilot
        </a>
        <div className="user">
          {me.avatarUrl && <img src={me.avatarUrl} alt="" className="avatar" />}
          <span>{me.login}</span>
          <button className="link" onClick={logout}>
            Sign out
          </button>
        </div>
      </header>
      <main>{chatMatch ? <Chat repoId={Number(chatMatch[1])} /> : <Repos />}</main>
    </div>
  );
}
