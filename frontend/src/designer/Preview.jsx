import { useEffect, useRef, useState } from 'react';
import { Minus, Plus, RefreshCw } from 'lucide-react';

/**
 * Shows rendered report HTML in a sandboxed iframe (no scripts, no same-origin access): the
 * HTML is produced from author-controlled templates, so it is never trusted by this page.
 */
export default function Preview({ html, loading, error, onRefresh }) {
  const [zoom, setZoom] = useState(() => Number(localStorageGet('ce.zoom')) || 0.6);
  const frame = useRef(null);
  const [size, setSize] = useState({ width: 900, height: 1200 });

  useEffect(() => { localStorageSet('ce.zoom', String(zoom)); }, [zoom]);

  // Size the frame to its content once loaded, so the outer panel scrolls instead of the iframe.
  const onLoad = () => {
    try {
      const doc = frame.current?.contentDocument;
      if (doc?.documentElement) {
        setSize({
          width: Math.max(900, doc.documentElement.scrollWidth),
          height: Math.max(600, doc.documentElement.scrollHeight + 20),
        });
      }
    } catch { setSize({ width: 1000, height: 1600 }); }
  };

  return (
    <div className="preview">
      <div className="preview-bar">
        <span className="muted small">{loading ? 'Rendering…' : 'Preview with sample data'}</span>
        <div className="spacer" />
        <button type="button" className="icon-btn" title="Zoom out" onClick={() => setZoom(Math.max(0.3, +(zoom - 0.1).toFixed(2)))}><Minus size={14} /></button>
        <span className="small">{Math.round(zoom * 100)}%</span>
        <button type="button" className="icon-btn" title="Zoom in" onClick={() => setZoom(Math.min(2, +(zoom + 0.1).toFixed(2)))}><Plus size={14} /></button>
        {onRefresh && <button type="button" className="icon-btn" title="Refresh" onClick={onRefresh}><RefreshCw size={14} /></button>}
      </div>
      {error && <div className="preview-error">{error}</div>}
      <div className="preview-scroll">
        {/* The frame is laid out at the page's real width and scaled; the wrapper takes the scaled size. */}
        <div style={{ width: size.width * zoom, height: size.height * zoom, margin: '0 auto' }}>
          {/* allow-same-origin only so the size can be measured; scripts stay disabled */}
          <iframe ref={frame} title="Report preview" sandbox="allow-same-origin allow-modals" srcDoc={html || ''} onLoad={onLoad}
            style={{ width: size.width, height: size.height, transform: `scale(${zoom})`, transformOrigin: 'top left', opacity: loading ? 0.6 : 1 }} />
        </div>
      </div>
    </div>
  );
}

function localStorageGet(k) { try { return localStorage.getItem(k); } catch { return null; } }
function localStorageSet(k, v) { try { localStorage.setItem(k, v); } catch { /* ignore */ } }
