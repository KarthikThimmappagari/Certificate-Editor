import { ArrowDown, ArrowUp, Plus, Trash2 } from 'lucide-react';
import { BLOCK_TYPES, FONTS, newBlock } from './blocks.js';
import { AssetSelect, Color, Field, ImageInput, Num, Select, Text, TextArea, Toggle } from './fields.jsx';
import { useWorkspace } from '../workspace.jsx';

const ALIGN = [{ value: '', label: 'Default' }, 'left', 'center', 'right'];

/** Editable list of rows (field items, table columns, signatures…). */
function ListEditor({ items, onChange, make, render, addLabel = 'Add' }) {
  const list = items || [];
  const set = (i, v) => onChange(list.map((x, j) => (j === i ? v : x)));
  const move = (i, d) => {
    const j = i + d;
    if (j < 0 || j >= list.length) return;
    const next = [...list];
    [next[i], next[j]] = [next[j], next[i]];
    onChange(next);
  };
  return (
    <div className="list-editor">
      {list.map((item, i) => (
        <div className="list-row" key={i}>
          <div className="list-row-body">{render(item, (v) => set(i, v), i)}</div>
          <div className="list-row-actions">
            <button type="button" className="icon-btn" title="Up" onClick={() => move(i, -1)}><ArrowUp size={12} /></button>
            <button type="button" className="icon-btn" title="Down" onClick={() => move(i, 1)}><ArrowDown size={12} /></button>
            <button type="button" className="icon-btn danger" title="Remove" onClick={() => onChange(list.filter((_, j) => j !== i))}><Trash2 size={12} /></button>
          </div>
        </div>
      ))}
      <button type="button" className="btn small ghost" onClick={() => onChange([...list, make()])}><Plus size={12} /> {addLabel}</button>
    </div>
  );
}

function HeaderProps({ p, set, assets }) {
  return (
    <>
      <Field label="Layout">
        <Select value={p.layout} onChange={(v) => set('layout', v)} options={[
          { value: 'logo-left', label: 'Logo left, name centred' },
          { value: 'logo-left-text-left', label: 'Logo left, name beside it' },
          { value: 'logo-center', label: 'Logo on top, centred' },
          { value: 'logo-right', label: 'Logo right' },
          { value: 'text-only', label: 'No logo' },
        ]} />
      </Field>
      <Field label="Logo">
        <Select value={p.logoSource} onChange={(v) => set('logoSource', v)} options={[
          { value: 'org', label: 'Organisation logo (Settings → Branding)' },
          { value: 'asset', label: 'From the image library' },
          { value: 'upload', label: 'Upload a logo' },
          { value: 'none', label: 'None' },
        ]} />
      </Field>
      {p.logoSource === 'upload' && <Field label="Logo image" wide><ImageInput value={p.logoData} onChange={(v) => set('logoData', v)} /></Field>}
      {p.logoSource === 'asset' && <Field label="Library image" wide><AssetSelect value={p.logoAsset} assets={assets} onChange={(v) => set('logoAsset', v)} /></Field>}
      <Field label="Logo height (mm)"><Num value={p.logoHeightMm} min={5} max={80} onChange={(v) => set('logoHeightMm', v)} /></Field>
      <Field label="Name" wide><Text value={p.name} onChange={(v) => set('name', v)} /></Field>
      <Field label="Name size (px)"><Num value={p.nameSize} min={8} max={60} onChange={(v) => set('nameSize', v)} /></Field>
      <Field label="Name colour"><Color value={p.nameColor} onChange={(v) => set('nameColor', v)} /></Field>
      <Field label="Name font" wide>
        <Select value={p.nameFont || ''} onChange={(v) => set('nameFont', v)} options={[{ value: '', label: 'Same as page' }, ...FONTS]} />
      </Field>
      <Field label="Lines under the name" wide>
        <ListEditor items={p.lines} onChange={(v) => set('lines', v)} make={() => ''} addLabel="Add line"
          render={(line, setLine) => <Text value={line} onChange={setLine} />} />
      </Field>
      <Field label="Line size (px)"><Num value={p.lineSize} min={6} max={30} onChange={(v) => set('lineSize', v)} /></Field>
      <Toggle label="Photo (image field) on the right" checked={p.showPhoto} onChange={(v) => set('showPhoto', v)} />
      {p.showPhoto && (
        <>
          <Field label="Photo field"><Text value={p.photoField} onChange={(v) => set('photoField', v)} mono /></Field>
          <Field label="Photo width (mm)"><Num value={p.photoWidthMm} onChange={(v) => set('photoWidthMm', v)} /></Field>
          <Field label="Photo height (mm)"><Num value={p.photoHeightMm} onChange={(v) => set('photoHeightMm', v)} /></Field>
        </>
      )}
      <Toggle label="Line under the letterhead" checked={p.rule} onChange={(v) => set('rule', v)} />
      {p.rule && (
        <>
          <Field label="Line thickness (px)"><Num value={p.ruleThickness} step={0.5} onChange={(v) => set('ruleThickness', v)} /></Field>
          <Field label="Line colour"><Color value={p.ruleColor} onChange={(v) => set('ruleColor', v)} allowEmpty={false} /></Field>
        </>
      )}
    </>
  );
}

function FieldsProps({ p, set }) {
  return (
    <>
      <Field label="Columns"><Num value={p.columns} min={1} max={4} onChange={(v) => set('columns', v)} /></Field>
      <Field label="Label width (%)"><Num value={p.labelWidthPct} min={10} max={80} onChange={(v) => set('labelWidthPct', v)} /></Field>
      <Field label="Separator"><Text value={p.separator} onChange={(v) => set('separator', v)} /></Field>
      <Field label="Value style">
        <Select value={p.valueStyle} onChange={(v) => set('valueStyle', v)} options={[
          { value: 'plain', label: 'Plain' }, { value: 'underline', label: 'Underlined' }, { value: 'dotted', label: 'Dotted line' },
        ]} />
      </Field>
      <Toggle label="Bold labels" checked={p.labelBold} onChange={(v) => set('labelBold', v)} />
      <Toggle label="Grid borders" checked={p.bordered} onChange={(v) => set('bordered', v)} />
      <Field label="Items (value: a field key like recipientName, or text with {{fields}})" wide>
        <ListEditor items={p.items} onChange={(v) => set('items', v)} make={() => ({ label: '', value: '' })} addLabel="Add item"
          render={(it, setIt) => (
            <div className="pair">
              <Text value={it.label} placeholder="Label" onChange={(v) => setIt({ ...it, label: v })} />
              <Text value={it.value} placeholder="recipientName" mono onChange={(v) => setIt({ ...it, value: v })} />
            </div>
          )} />
      </Field>
    </>
  );
}

function StaticTableProps({ p, set, patch }) {
  const cols = Math.max(1, p.headers?.length || 1);
  return (
    <>
      <Field label="Caption" wide><Text value={p.caption} onChange={(v) => set('caption', v)} /></Field>
      <Field label="Header background"><Color value={p.headerBg} onChange={(v) => set('headerBg', v)} allowEmpty={false} /></Field>
      <Field label="Font size (0 = page)"><Num value={p.fontSize} min={0} max={24} onChange={(v) => set('fontSize', v)} /></Field>
      <Field label="Column headers" wide>
        <ListEditor items={p.headers} addLabel="Add column" make={() => ''}
          onChange={(h) => patch({ headers: h, rows: (p.rows || []).map((r) => h.map((_, i) => r[i] ?? '')) })}
          render={(h, setH) => <Text value={h} onChange={setH} />} />
      </Field>
      <Field label="Rows (cells may use {{fields}})" wide>
        <ListEditor items={p.rows} onChange={(v) => set('rows', v)} make={() => Array(cols).fill('')} addLabel="Add row"
          render={(row, setRow) => (
            <div className="cells">
              {Array.from({ length: cols }).map((_, i) => (
                <Text key={i} value={row[i]} onChange={(v) => setRow(Array.from({ length: cols }, (_, j) => (j === i ? v : row[j] ?? '')))} />
              ))}
            </div>
          )} />
      </Field>
    </>
  );
}

function SignatureProps({ p, set, assets }) {
  const signatories = useWorkspace()?.brandKit?.signatories || [];
  return (
    <>
      <Field label="Space above (mm)"><Num value={p.gapMm} min={0} max={80} onChange={(v) => set('gapMm', v)} /></Field>
      <Field label="Alignment (single signature)"><Select value={p.align} onChange={(v) => set('align', v)} options={['left', 'center', 'right']} /></Field>
      <Toggle label="Line above each label" checked={p.line} onChange={(v) => set('line', v)} />
      <Field label="Signatures" wide>
        <ListEditor items={p.items} onChange={(v) => set('items', v)} addLabel="Add signature"
          make={() => ({ label: '', name: '', imageData: '' })}
          render={(it, setIt) => (
            <div className="stack">
              {signatories.length > 0 && (
                <label className="field"><span className="field-label">From the brand kit</span>
                  <select value={it.brandSignatory || ''} onChange={(e) => setIt({ ...it, brandSignatory: e.target.value })}>
                    <option value="">No: type the details below</option>
                    {signatories.map((s) => <option key={s.key} value={s.key}>{s.name}, {s.title}</option>)}</select></label>)}
              {it.brandSignatory ? <p className="muted small">Name, title and signature come from the brand kit.</p> : <>
              <div className="pair">
                <Text value={it.label} placeholder="Principal" onChange={(v) => setIt({ ...it, label: v })} />
                <Text value={it.name} placeholder="Name (optional)" onChange={(v) => setIt({ ...it, name: v })} />
              </div>
              <ImageInput value={it.imageData} onChange={(v) => setIt({ ...it, imageData: v })} />
              <AssetSelect value={it.imageAsset} assets={assets} onChange={(v) => setIt({ ...it, imageAsset: v })} />
              </>}
            </div>
          )} />
      </Field>
    </>
  );
}

function ColumnsProps({ block, p, set, onAddToColumn }) {
  const types = Object.entries(BLOCK_TYPES).filter(([t]) => t !== 'columns' && t !== 'header');
  return (
    <>
      <Field label="Gap (mm)"><Num value={p.gapMm} min={0} max={30} onChange={(v) => set('gapMm', v)} /></Field>
      <Field label="Columns" wide>
        <ListEditor items={p.columns} onChange={(v) => set('columns', v)} addLabel="Add column"
          make={() => ({ widthPct: 30, blocks: [] })}
          render={(c, setC, i) => (
            <div className="stack">
              <div className="pair">
                <span className="muted small">Column {i + 1} · {c.blocks?.length || 0} block(s) · width %</span>
                <Num value={c.widthPct} min={5} max={100} onChange={(v) => setC({ ...c, widthPct: v })} />
              </div>
              <select name={`addToColumn-${block.id}-${i}`} value="" onChange={(e) => e.target.value && onAddToColumn(block.id, i, newBlock(e.target.value))}>
                <option value="">+ Add a block to this column…</option>
                {types.map(([t, d]) => <option key={t} value={t}>{d.label}</option>)}
              </select>
            </div>
          )} />
      </Field>
    </>
  );
}

function TypeProps({ block, set, patch, catalog, onAddToColumn, assets }) {
  const p = block.props;
  switch (block.type) {
    case 'header': return <HeaderProps p={p} set={set} assets={assets} />;
    case 'title':
      return (
        <>
          <Field label="Text" wide><Text value={p.text} onChange={(v) => set('text', v)} /></Field>
          <Field label="Subtitle" wide><Text value={p.subtitle} onChange={(v) => set('subtitle', v)} /></Field>
          <Field label="Size (px)"><Num value={p.size} min={8} max={60} onChange={(v) => set('size', v)} /></Field>
          <Field label="Letter spacing (px)"><Num value={p.letterSpacing} min={0} max={10} step={0.5} onChange={(v) => set('letterSpacing', v)} /></Field>
          <Field label="Colour"><Color value={p.color} onChange={(v) => set('color', v)} /></Field>
          <Toggle label="Underline" checked={p.underline} onChange={(v) => set('underline', v)} />
        </>
      );
    case 'fields': return <FieldsProps p={p} set={set} />;
    case 'paragraph':
      return (
        <>
          <Field label="Text (Enter = new line, **bold**, {{fields}})" wide><TextArea rows={8} value={p.text} onChange={(v) => set('text', v)} /></Field>
          <Field label="Filled-in values look">
            <Select value={p.highlightValues} onChange={(v) => set('highlightValues', v)} options={[
              { value: 'bold', label: 'Bold' }, { value: 'underline', label: 'Bold + underline' },
              { value: 'dotted', label: 'Bold + dotted line' }, { value: 'none', label: 'Plain' },
            ]} />
          </Field>
          <Field label="Line height"><Num value={p.lineHeight} min={1} max={4} step={0.1} onChange={(v) => set('lineHeight', v)} /></Field>
          <Toggle label="Italic" checked={p.italic} onChange={(v) => set('italic', v)} />
          <Toggle label="Justify" checked={p.justify} onChange={(v) => set('justify', v)} />
        </>
      );
    case 'staticTable': return <StaticTableProps p={p} set={set} patch={patch} />;
    case 'remarks':
      return (
        <>
          <Field label="Label" wide><Text value={p.label} onChange={(v) => set('label', v)} /></Field>
          <Field label="Value (field or text)" wide><Text value={p.value} mono onChange={(v) => set('value', v)} /></Field>
          <Field label="Min height (mm)"><Num value={p.minHeightMm} onChange={(v) => set('minHeightMm', v)} /></Field>
          <Toggle label="Boxed" checked={p.boxed} onChange={(v) => set('boxed', v)} />
        </>
      );
    case 'signatures': return <SignatureProps p={p} set={set} assets={assets} />;
    case 'image':
      return (
        <>
          <Field label="Image">
            <Select value={p.source} onChange={(v) => set('source', v)} options={[
              { value: 'field', label: 'From an image field (e.g. photo)' },
              { value: 'logo', label: 'Organisation logo' },
              { value: 'asset', label: 'From the image library' },
              { value: 'upload', label: 'Upload an image' },
            ]} />
          </Field>
          {p.source === 'asset' && <Field label="Library image" wide><AssetSelect value={p.asset} assets={assets} onChange={(v) => set('asset', v)} /></Field>}
          <Toggle label="Full width (header / footer banner)" checked={p.fullWidth} onChange={(v) => set('fullWidth', v)} />
          {p.source === 'field' && <Field label="Field"><Text value={p.field} mono onChange={(v) => set('field', v)} /></Field>}
          {p.source === 'upload' && <Field label="Image" wide><ImageInput value={p.data} onChange={(v) => set('data', v)} /></Field>}
          <Field label="Width (mm)"><Num value={p.widthMm} onChange={(v) => set('widthMm', v)} /></Field>
          <Field label="Height (mm)"><Num value={p.heightMm} onChange={(v) => set('heightMm', v)} /></Field>
          <Field label="Shape"><Select value={p.shape} onChange={(v) => set('shape', v)} options={['rect', 'rounded', 'circle']} /></Field>
          <Field label="Border colour"><Color value={p.borderColor} onChange={(v) => set('borderColor', v)} /></Field>
        </>
      );
    case 'barcode':
      return (
        <>
          <Field label="Field"><Text value={p.field} mono onChange={(v) => set('field', v)} /></Field>
          <Field label="Width (mm)"><Num value={p.widthMm} onChange={(v) => set('widthMm', v)} /></Field>
          <Field label="Height (mm)"><Num value={p.heightMm} onChange={(v) => set('heightMm', v)} /></Field>
          <Field label="Alignment"><Select value={p.align} onChange={(v) => set('align', v)} options={['left', 'center', 'right']} /></Field>
          <Toggle label="Print the value under the bars" checked={p.showText} onChange={(v) => set('showText', v)} />
        </>
      );
    case 'qr':
      return (
        <>
          <Field label="The code opens" wide><Select value={p.target || 'verify'} onChange={(v) => set('target', v)}
            options={[{ value: 'verify', label: 'The certificate verification page' }, { value: 'url', label: 'A web address (brochures, handouts)' }]} /></Field>
          {p.target === 'url'
            ? <Field label="Web address" wide><Text value={p.url} placeholder="https://" onChange={(v) => set('url', v)} /></Field>
            : <p className="muted small" style={{ gridColumn: '1 / -1', margin: 0 }}>
              Prints a QR code linking to the public verification page of each issued certificate. Hidden when verification is
              turned off in Settings. Previews link to a sample page.
            </p>}
          <Field label="Size (mm)"><Num value={p.sizeMm} min={10} max={80} onChange={(v) => set('sizeMm', v)} /></Field>
          <Field label="Alignment"><Select value={p.align} onChange={(v) => set('align', v)} options={['left', 'center', 'right']} /></Field>
          <Field label="Caption under the code" wide><Text value={p.caption} onChange={(v) => set('caption', v)} /></Field>
        </>
      );
    case 'columns': return <ColumnsProps block={block} p={p} set={set} onAddToColumn={onAddToColumn} />;
    case 'spacer': return <Field label="Height (mm)"><Num value={p.heightMm} onChange={(v) => set('heightMm', v)} /></Field>;
    case 'divider':
      return (
        <>
          <Field label="Thickness (px)"><Num value={p.thickness} step={0.5} onChange={(v) => set('thickness', v)} /></Field>
          <Field label="Colour"><Color value={p.color} onChange={(v) => set('color', v)} allowEmpty={false} /></Field>
          <Field label="Style"><Select value={p.lineStyle} onChange={(v) => set('lineStyle', v)} options={['solid', 'dashed', 'dotted', 'double']} /></Field>
        </>
      );
    case 'footer': return <Field label="Text" wide><TextArea rows={3} value={p.text} onChange={(v) => set('text', v)} /></Field>;
    case 'html': return <Field label="HTML (Handlebars: {{field}}, {{#each list}}…{{/each}})" wide><TextArea rows={14} mono value={p.html} onChange={(v) => set('html', v)} /></Field>;
    case 'pagebreak': return (
      <p className="muted small">
        The blocks after this one continue on a new sheet, with the page border, background and watermark repeated.
        Use it for content that does not fit on one page. It has no effect inside columns. For a separate back page
        with its own layout, use <b>Add page</b> instead.
      </p>
    );
    default: return <p className="muted">Unknown block type.</p>;
  }
}

function StyleProps({ style, setStyle }) {
  const s = style || {};
  const set = (k, v) => setStyle({ ...s, [k]: v });
  return (
    <>
      <Field label="Align"><Select value={s.align || ''} onChange={(v) => set('align', v)} options={ALIGN} /></Field>
      <Field label="Font size (0 = default)"><Num value={s.fontSize || 0} min={0} max={60} step={0.5} onChange={(v) => set('fontSize', v)} /></Field>
      <Field label="Text colour"><Color value={s.color} onChange={(v) => set('color', v)} /></Field>
      <Field label="Background"><Color value={s.background} onChange={(v) => set('background', v)} /></Field>
      <Field label="Space above (mm)"><Num value={s.marginTopMm ?? 0} min={0} onChange={(v) => set('marginTopMm', v)} /></Field>
      <Field label="Space below (mm)"><Num value={s.marginBottomMm ?? 2} min={0} onChange={(v) => set('marginBottomMm', v)} /></Field>
      <Field label="Padding (mm)"><Num value={s.paddingMm || 0} min={0} onChange={(v) => set('paddingMm', v)} /></Field>
      <div className="toggles">
        <Toggle label="Bold" checked={s.bold} onChange={(v) => set('bold', v)} />
        <Toggle label="Italic" checked={s.italic} onChange={(v) => set('italic', v)} />
        <Toggle label="UPPERCASE" checked={s.uppercase} onChange={(v) => set('uppercase', v)} />
        <Toggle label="Box border" checked={s.border} onChange={(v) => set('border', v)} />
      </div>
    </>
  );
}

export default function PropertyPanel({ block, onChange, catalog, onAddToColumn, assets }) {
  if (!block) return <p className="muted pad">Select a block on the left to edit it, or open Page &amp; theme.</p>;
  const def = BLOCK_TYPES[block.type];
  const set = (key, value) => onChange({ ...block, props: { ...block.props, [key]: value } });
  const patch = (values) => onChange({ ...block, props: { ...block.props, ...values } });
  return (
    <div className="props">
      <h3>{def?.label || block.type}</h3>
      <section className="form-grid">
        <TypeProps block={block} set={set} patch={patch} catalog={catalog} onAddToColumn={onAddToColumn} assets={assets} />
      </section>
      <h4>Style</h4>
      <section className="form-grid">
        <StyleProps style={block.style} setStyle={(style) => onChange({ ...block, style })} />
      </section>
      <h4>Visibility</h4>
      <section className="form-grid">
        <Field label="Print only when this field has a value" hint="e.g. photo — leave blank to always print" wide>
          <Text value={block.showIf} mono onChange={(v) => onChange({ ...block, showIf: v })} />
        </Field>
      </section>
    </div>
  );
}
