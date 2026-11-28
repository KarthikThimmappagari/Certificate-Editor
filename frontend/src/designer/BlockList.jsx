import { useState } from 'react';
import { ArrowDown, ArrowUp, Copy, Eye, EyeOff, GripVertical, Trash2 } from 'lucide-react';
import { BLOCK_TYPES } from './blocks.js';

function summary(block) {
  const p = block.props || {};
  const text = p.text || p.name || p.caption || p.label || p.title || p.source || '';
  return String(text).replace(/\s+/g, ' ').slice(0, 42);
}

/** Outline of the page: select, reorder (drag or arrows), hide, duplicate, delete. Nested for columns. */
export default function BlockList({ blocks, selectedId, onSelect, onMove, onMoveBefore, onToggle, onDuplicate, onDelete, depth = 0 }) {
  const [dragOver, setDragOver] = useState(null);

  return (
    <ul className={`block-list depth-${depth}`}>
      {blocks.map((b) => {
        const def = BLOCK_TYPES[b.type] || { label: b.type };
        const Icon = def.icon;
        return (
          <li key={b.id}>
            <div
              className={`block-item${b.id === selectedId ? ' selected' : ''}${b.hidden ? ' is-hidden' : ''}${dragOver === b.id ? ' drag-over' : ''}`}
              draggable
              onDragStart={(e) => { e.stopPropagation(); e.dataTransfer.setData('text/block-id', b.id); e.dataTransfer.effectAllowed = 'move'; }}
              onDragOver={(e) => { e.preventDefault(); e.stopPropagation(); setDragOver(b.id); }}
              onDragLeave={() => setDragOver(null)}
              onDrop={(e) => {
                e.preventDefault(); e.stopPropagation(); setDragOver(null);
                const id = e.dataTransfer.getData('text/block-id');
                if (id) onMoveBefore(id, b.id);
              }}
              onClick={() => onSelect(b.id)}
            >
              <GripVertical size={14} className="grip" />
              {Icon && <Icon size={14} />}
              <div className="block-text">
                <span className="block-type">{def.label}</span>
                <span className="block-summary">{summary(b)}</span>
              </div>
              <div className="block-actions" onClick={(e) => e.stopPropagation()}>
                <button type="button" className="icon-btn" title="Move up" onClick={() => onMove(b.id, -1)}><ArrowUp size={12} /></button>
                <button type="button" className="icon-btn" title="Move down" onClick={() => onMove(b.id, 1)}><ArrowDown size={12} /></button>
                <button type="button" className="icon-btn" title={b.hidden ? 'Show' : 'Hide'} onClick={() => onToggle(b.id)}>
                  {b.hidden ? <EyeOff size={12} /> : <Eye size={12} />}
                </button>
                <button type="button" className="icon-btn" title="Duplicate" onClick={() => onDuplicate(b.id)}><Copy size={12} /></button>
                <button type="button" className="icon-btn danger" title="Delete" onClick={() => onDelete(b.id)}><Trash2 size={12} /></button>
              </div>
            </div>
            {b.type === 'columns' && (
              <div className="column-children">
                {(b.props.columns || []).map((col, i) => (
                  <div key={i} className="column-slot">
                    <span className="column-label">Column {i + 1}</span>
                    {col.blocks?.length
                      ? <BlockList blocks={col.blocks} selectedId={selectedId} onSelect={onSelect} onMove={onMove}
                          onMoveBefore={onMoveBefore} onToggle={onToggle} onDuplicate={onDuplicate} onDelete={onDelete} depth={depth + 1} />
                      : <span className="muted small">Empty. Select the Columns block to add blocks.</span>}
                  </div>
                ))}
              </div>
            )}
          </li>
        );
      })}
    </ul>
  );
}
