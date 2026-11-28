import { FONTS, PAGE_SIZES } from './blocks.js';
import { useWorkspace } from '../workspace.jsx';
import { AssetSelect, Color, Field, ImageInput, Num, Select, Text, TextArea, Toggle } from './fields.jsx';

export default function PageThemePanel({ design, onChange, assets }) {
  const page = design.page || {};
  const theme = design.theme || {};
  const border = theme.border || {};
  const wm = theme.watermark || {};
  const bg = theme.background || {};
  const setBg = (k, v) => setTheme('background', { ...bg, [k]: v });
  const margin = page.margin || [10, 10, 10, 10];

  const setPage = (k, v) => onChange({ ...design, page: { ...page, [k]: v } });
  const setTheme = (k, v) => onChange({ ...design, theme: { ...theme, [k]: v } });
  const setBorder = (k, v) => setTheme('border', { ...border, [k]: v });
  const setWm = (k, v) => setTheme('watermark', { ...wm, [k]: v });
  const setMargin = (i, v) => setPage('margin', margin.map((m, j) => (j === i ? v : m)));
  const ws = useWorkspace();
  // Copies the brand kit into this design's theme; the design keeps its own copy, so later edits stay possible.
  const applyBrand = () => {
    const kit = ws?.brandKit || {};
    const primary = ws?.branding?.primaryColor || theme.primaryColor;
    onChange({ ...design, theme: { ...theme, primaryColor: primary, ...(kit.fontFamily ? { fontFamily: kit.fontFamily } : {}),
      border: { ...border, color: border.style && border.style !== 'none' ? (kit.secondaryColor || primary) : border.color } } });
  };

  return (
    <div className="props">
      <h3>Page &amp; theme</h3>
      <div className="row-actions" style={{ marginBottom: 8 }}>
        <button type="button" className="btn small" onClick={applyBrand}>Apply brand kit</button>
        <span className="muted small">Uses the colours and font from Settings → Brand kit.</span>
      </div>
      <h4>Paper</h4>
      <section className="form-grid">
        <Field label="Size" wide><Select value={page.size} onChange={(v) => setPage('size', v)} options={PAGE_SIZES} /></Field>
        <Field label="Orientation"><Select value={page.orientation} onChange={(v) => setPage('orientation', v)} options={['PORTRAIT', 'LANDSCAPE']} /></Field>
        <Field label="Margin top (mm)"><Num value={margin[0]} min={0} max={60} step={0.5} onChange={(v) => setMargin(0, v)} /></Field>
        <Field label="Right"><Num value={margin[1]} min={0} max={60} step={0.5} onChange={(v) => setMargin(1, v)} /></Field>
        <Field label="Bottom"><Num value={margin[2]} min={0} max={60} step={0.5} onChange={(v) => setMargin(2, v)} /></Field>
        <Field label="Left"><Num value={margin[3]} min={0} max={60} step={0.5} onChange={(v) => setMargin(3, v)} /></Field>
        <Field label="Double-sided printing" wide>
          <Toggle checked={!!page.duplex} onChange={(v) => setPage('duplex', v)}
            label="Start every certificate on a new sheet (adds a blank back when a certificate has an odd number of pages)" />
        </Field>
      </section>
      <h4>Text</h4>
      <section className="form-grid">
        <Field label="Font" wide><Select value={theme.fontFamily} onChange={(v) => setTheme('fontFamily', v)} options={FONTS} /></Field>
        <Field label="Base size (px)"><Num value={theme.fontSize} min={6} max={30} step={0.5} onChange={(v) => setTheme('fontSize', v)} /></Field>
        <Field label="Line height"><Num value={theme.lineHeight} min={1} max={3} step={0.05} onChange={(v) => setTheme('lineHeight', v)} /></Field>
        <Field label="Text colour"><Color value={theme.textColor} onChange={(v) => setTheme('textColor', v)} allowEmpty={false} /></Field>
        <Field label="Accent colour (organisation name)"><Color value={theme.primaryColor} onChange={(v) => setTheme('primaryColor', v)} allowEmpty={false} /></Field>
      </section>
      <h4>Page border</h4>
      <section className="form-grid">
        <Field label="Style">
          <Select value={border.style || 'none'} onChange={(v) => setBorder('style', v)}
            options={['none', 'solid', 'double', 'dashed', 'dotted', 'groove', 'ridge']} />
        </Field>
        {border.style && border.style !== 'none' && (
          <>
            <Field label="Width (px)"><Num value={border.width} min={0.5} max={12} step={0.5} onChange={(v) => setBorder('width', v)} /></Field>
            <Field label="Colour"><Color value={border.color} onChange={(v) => setBorder('color', v)} allowEmpty={false} /></Field>
            <Field label="Inner padding (mm)"><Num value={border.padding} min={0} max={30} onChange={(v) => setBorder('padding', v)} /></Field>
            <Field label="Corner radius (mm)"><Num value={border.radius} min={0} max={20} onChange={(v) => setBorder('radius', v)} /></Field>
          </>
        )}
        <Toggle label="Stretch the frame to the full page height" checked={border.fullHeight} onChange={(v) => setBorder('fullHeight', v)} />
      </section>
      <h4>Background image</h4>
      <section className="form-grid">
        <Field label="Image from the library (blank = none)" wide>
          <AssetSelect value={bg.asset} assets={assets} onChange={(v) => setBg('asset', v)} />
        </Field>
        {bg.asset && (
          <>
            <Field label="Fit"><Select value={bg.fit || 'cover'} onChange={(v) => setBg('fit', v)} options={['cover', 'contain', 'fill']} /></Field>
            <Field label="Opacity"><Num value={bg.opacity ?? 1} min={0.02} max={1} step={0.05} onChange={(v) => setBg('opacity', v)} /></Field>
            <Toggle label="Tip: turn on 'Stretch the frame to the full page height' so the picture covers the page" checked={!!border.fullHeight} onChange={(v) => setBorder('fullHeight', v)} />
          </>
        )}
      </section>
      <h4>Watermark</h4>
      <section className="form-grid">
        <Field label="Type">
          <Select value={wm.type || 'none'} onChange={(v) => setWm('type', v)} options={[
            { value: 'none', label: 'None' }, { value: 'logo', label: 'Logo' }, { value: 'text', label: 'Text' },
          ]} />
        </Field>
        {wm.type === 'logo' && (
          <Field label="Logo">
            <Select value={wm.source || 'org'} onChange={(v) => setWm('source', v)} options={[
              { value: 'org', label: 'Organisation logo' }, { value: 'asset', label: 'Image library' }, { value: 'upload', label: 'Upload' },
            ]} />
          </Field>
        )}
        {wm.type === 'logo' && wm.source === 'asset' && <Field label="Library image" wide><AssetSelect value={wm.asset} assets={assets} onChange={(v) => setWm('asset', v)} /></Field>}
        {wm.type === 'logo' && wm.source === 'upload' && <Field label="Image" wide><ImageInput value={wm.data} onChange={(v) => setWm('data', v)} /></Field>}
        {wm.type === 'text' && <Field label="Text" wide><Text value={wm.text} onChange={(v) => setWm('text', v)} /></Field>}
        {wm.type && wm.type !== 'none' && (
          <>
            <Field label="Size (mm)"><Num value={wm.sizeMm} min={20} max={250} onChange={(v) => setWm('sizeMm', v)} /></Field>
            <Field label="Opacity"><Num value={wm.opacity} min={0.02} max={0.5} step={0.01} onChange={(v) => setWm('opacity', v)} /></Field>
          </>
        )}
      </section>
      <h4>Extra CSS (advanced)</h4>
      <section className="form-grid">
        <Field label="Applied after the generated styles" wide>
          <TextArea rows={5} mono value={theme.customCss} onChange={(v) => setTheme('customCss', v)} placeholder=".crs-title { letter-spacing: 2px; }" />
        </Field>
      </section>
    </div>
  );
}
