import { useEffect, useRef, useState } from "preact/hooks";
import * as Splash from "../core/splash";
import { setError, notify, readSplash, writeSplash, useStore } from "../store";
import { Card, Switch, download, stamp } from "./kit";

function Preview({ raw, layout }: { raw: Uint8Array; layout: Splash.Layout }) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const c = ref.current!, g = c.getContext("2d")!;
    c.width = Splash.W; c.height = Splash.H;
    const px = Splash.unpack(raw, layout), img = g.createImageData(Splash.W, Splash.H);
    for (let i = 0; i < px.length; i++) { img.data[i * 4] = (px[i] >> 16) & 255; img.data[i * 4 + 1] = (px[i] >> 8) & 255; img.data[i * 4 + 2] = px[i] & 255; img.data[i * 4 + 3] = 255; }
    g.putImageData(img, 0, 0);
  }, [raw, layout]);
  return <canvas class="splash" ref={ref} role="img" aria-label="Start-up picture preview" />;
}

/** Fit or fill a user picture into 240x320 and return packed RGB. */
async function toPixels(file: File, fit: boolean): Promise<Int32Array> {
  const bmp = await createImageBitmap(file);
  const c = document.createElement("canvas"); c.width = Splash.W; c.height = Splash.H;
  const g = c.getContext("2d")!;
  g.fillStyle = "#000"; g.fillRect(0, 0, c.width, c.height);
  const s = (fit ? Math.min : Math.max)(Splash.W / bmp.width, Splash.H / bmp.height);
  g.imageSmoothingQuality = "high";
  g.drawImage(bmp, (Splash.W - bmp.width * s) / 2, (Splash.H - bmp.height * s) / 2, bmp.width * s, bmp.height * s);
  const d = g.getImageData(0, 0, Splash.W, Splash.H).data, out = new Int32Array(Splash.W * Splash.H);
  for (let i = 0; i < out.length; i++) out[i] = (d[i * 4] << 16) | (d[i * 4 + 1] << 8) | d[i * 4 + 2];
  return out;
}

export function SplashScreen() {
  const { loaded } = useStore();
  const [current, setCurrent] = useState<Uint8Array | null>(null);
  const [next, setNext] = useState<Uint8Array | null>(null);
  const [swap, setSwap] = useState(false);
  const [fit, setFit] = useState(true);
  const file = useRef<File | null>(null);
  const layout: Splash.Layout = { bgr: swap, littleEndian: true };
  const demo = loaded?.source === "demo";
  const pick = async (f: File) => { file.current = f; try { setNext(Splash.pack(await toPixels(f, fit), layout)); } catch (e) { setError(e); } };
  useEffect(() => { if (file.current) void pick(file.current); }, [fit, swap]);
  return (
    <div class="stack">
      <Card title="Start-up picture" info="The picture the radio shows when it switches on: 240 × 320 pixels, stored as raw 16-bit colour (RGB565, little-endian, red in the top bits on the radio this was confirmed on). This tool reads it, saves it, and can replace it. The previous picture is always saved to a file before anything is overwritten.">
        <p class="small muted">Back it up first, then upload a replacement. Power-cycle the radio to see a new picture.</p>
        <div class="row">
          <button class="btn" disabled={demo} onClick={async () => { const r = await readSplash(); if (r) setCurrent(r); }}>Read from the radio</button>
          {current && <>
            <button class="btn alt" onClick={() => download(`startup-picture-${stamp()}.bin`, current)}>Save raw (.bin)</button>
          </>}
        </div>
        {demo && <p class="small muted">The demo radio has no picture to read.</p>}
        {current && <div class="row" style="margin-top:.8rem;align-items:flex-start"><Preview raw={current} layout={layout} /><div><p class="small">Current picture. If the colours look wrong (red and blue swapped), turn this on:</p><Switch label="Swap red and blue" checked={swap} onChange={setSwap} /></div></div>}
      </Card>
      <Card title="Upload a replacement">
        <label class="f"><span class="lab">Choose a picture (PNG, JPEG, WebP)</span><input type="file" accept="image/*" onChange={(e) => { const f = (e.target as HTMLInputElement).files?.[0]; if (f) void pick(f); }} /></label>
        <Switch label="Fit the whole picture (black bars) instead of filling the screen" checked={fit} onChange={setFit} />
        {next && <div class="row" style="align-items:flex-start;margin-top:.6rem"><Preview raw={next} layout={layout} />
          <div><p class="small">This is how it will look. Writing replaces the picture on the radio. The picture that is there now is saved to your downloads first.</p>
            <button class="btn" disabled={demo} onClick={() => void writeSplash(next, (old) => { download(`startup-picture-before-${stamp()}.bin`, old); notify("Saved the previous picture, writing the new one…"); })}>Write to the radio</button></div></div>}
      </Card>
    </div>
  );
}
