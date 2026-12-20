import { useEffect, useState } from "preact/hooks";
import { Channels } from "./ui/channels";
import { PasswordDialog } from "./ui/password";
import { ContactsScreen } from "./ui/contacts";
import { Docs, firstDoc } from "./ui/docs";
import { Dialog, Progress } from "./ui/kit";
import { RadioHome } from "./ui/radio";
import { Review } from "./ui/review";
import { Settings } from "./ui/settings";
import { SplashScreen } from "./ui/splash";
import { TalkGroups } from "./ui/talkgroups";
import { clearError, editCount, notify, undo, useStore } from "./store";

const TABS: [string, string, string][] = [["radio", "Radio", "◉"], ["channels", "Channels", "☰"], ["talk", "Talk groups", "☷"], ["contacts", "Contacts", "☺"], ["settings", "Settings", "⚙"], ["docs", "Docs", "?"]];
const TITLES: Record<string, string> = { radio: "Radio", channels: "Channels", talk: "Talk groups", contacts: "Contacts", settings: "Settings", docs: "Documentation", review: "Review & write", splash: "Start-up picture" };

function useRoute(): string[] {
  const get = () => (location.hash.replace(/^#\/?/, "") || "radio").split("/");
  const [r, setR] = useState(get());
  useEffect(() => { const f = () => setR(get()); addEventListener("hashchange", f); return () => removeEventListener("hashchange", f); }, []);
  return r;
}

export function App() {
  const st = useStore();
  const [route, arg] = useRoute();
  const edits = st.loaded ? editCount() : 0;
  useEffect(() => { if (!st.notice) return; const t = setTimeout(() => notify(null), 6000); return () => clearTimeout(t); }, [st.notice]);
  useEffect(() => { document.title = `${TITLES[route] ?? "DM-32UV"} · DM-32UV Tools`; scrollTo(0, 0); }, [route]);
  const body = (() => {
    switch (route) {
      case "channels": return <Channels />;
      case "talk": return <TalkGroups />;
      case "contacts": return <ContactsScreen />;
      case "settings": return <Settings />;
      case "review": return <Review />;
      case "splash": return <SplashScreen />;
      case "docs": return <Docs slug={arg ?? firstDoc()} />;
      default: return <RadioHome />;
    }
  })();
  return (
    <div class="app">
      <header class="top">
        <a class="logo-link" href="/" aria-label="DM-32UV Tools home"><img class="logo-sm" src="/favicon-48.png" width="32" height="32" alt="" /></a>
        <div class="grow"><div class="brand">DM-32UV Tools</div><div class="title">{TITLES[route] ?? "Radio"}</div></div>
        {st.loaded && <span class="pill">{st.loaded.source === "demo" ? "demo data" : st.loaded.source}</span>}
        {st.history.length > 0 && <button class="btn sm plain" onClick={undo}>Undo</button>}
        {st.loaded && <a class={"btn sm" + (edits ? "" : " plain")} href="#/review">{edits ? `Review ${edits}` : "Review"}</a>}
      </header>
      <nav class="tabs" aria-label="Main">
        {TABS.map(([k, label, ic]) => <a key={k} href={`#/${k}`} aria-current={route === k ? "page" : undefined}><span class="ic" aria-hidden="true">{ic}</span>{label}</a>)}
      </nav>
      <main id="main">{body}</main>
      {st.notice && <div class="toast" role="status">{st.notice}</div>}
      {st.busy && <div class="busy" role="alertdialog" aria-live="polite" aria-label="Working"><div class="dlg"><h2>{st.busy.label}…</h2><p class="muted small">Keep the cable connected and the radio on. Don't close this tab.</p><Progress done={st.busy.done} total={st.busy.total} /></div></div>}
      {st.error && <Dialog title="Something went wrong" onClose={clearError} actions={<><button class="btn plain" onClick={() => void navigator.clipboard?.writeText(st.error ?? "")}>Copy</button><button class="btn" onClick={clearError}>OK</button></>}><div class="body">{st.error}</div></Dialog>}
      {st.pw && <PasswordDialog ask={st.pw} />}
      {st.ask && <Dialog title={st.ask.title} onClose={() => st.ask!.resolve(false)} actions={<><button class="btn plain" onClick={() => st.ask!.resolve(false)}>Cancel</button><button class="btn" onClick={() => st.ask!.resolve(true)}>{st.ask.ok}</button></>}><div class="body">{st.ask.body}</div></Dialog>}
    </div>
  );
}
