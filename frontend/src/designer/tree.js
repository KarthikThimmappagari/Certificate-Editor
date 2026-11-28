// Immutable helpers for the block tree. Blocks live in design.blocks, and one level deeper
// inside a "columns" block: props.columns[i].blocks.
import { newId } from './blocks.js';

/** Calls fn(list, index, parentInfo) for the list that contains the block with this id. */
function locate(blocks, id, parent = null) {
  for (let i = 0; i < blocks.length; i++) {
    const b = blocks[i];
    if (b.id === id) return { list: blocks, index: i, parent };
    if (b.type === 'columns') {
      for (let c = 0; c < (b.props.columns || []).length; c++) {
        const hit = locate(b.props.columns[c].blocks || [], id, { block: b, column: c });
        if (hit) return hit;
      }
    }
  }
  return null;
}

export function findBlock(blocks, id) {
  const hit = locate(blocks, id);
  return hit ? hit.list[hit.index] : null;
}

export function findParent(blocks, id) {
  return locate(blocks, id)?.parent ?? null;
}

/** Rebuild the tree, replacing the list that holds `id` with fn(list). */
function mapListOf(blocks, id, fn) {
  if (blocks.some((b) => b.id === id)) return fn(blocks);
  return blocks.map((b) => {
    if (b.type !== 'columns') return b;
    const columns = b.props.columns.map((col) => {
      const next = mapListOf(col.blocks || [], id, fn);
      return next === col.blocks ? col : { ...col, blocks: next };
    });
    return columns.some((c, i) => c !== b.props.columns[i]) ? { ...b, props: { ...b.props, columns } } : b;
  });
}

export function updateBlock(blocks, id, patch) {
  return mapListOf(blocks, id, (list) => list.map((b) => (b.id === id ? patch(b) : b)));
}

export function removeBlock(blocks, id) {
  return mapListOf(blocks, id, (list) => list.filter((b) => b.id !== id));
}

export function moveBlock(blocks, id, delta) {
  return mapListOf(blocks, id, (list) => {
    const i = list.findIndex((b) => b.id === id);
    const j = i + delta;
    if (j < 0 || j >= list.length) return list;
    const next = [...list];
    [next[i], next[j]] = [next[j], next[i]];
    return next;
  });
}

/** Move `id` to sit before `targetId` (drag and drop within or across lists). */
export function moveBefore(blocks, id, targetId) {
  if (id === targetId) return blocks;
  const block = findBlock(blocks, id);
  if (!block || findBlock([block], targetId)) return blocks; // no dropping a container into itself
  const without = removeBlock(blocks, id);
  return mapListOf(without, targetId, (list) => {
    const i = list.findIndex((b) => b.id === targetId);
    return [...list.slice(0, i), block, ...list.slice(i)];
  });
}

/** Insert after `afterId`, or at the end of the top level when afterId is not found. */
export function insertAfter(blocks, afterId, block) {
  if (afterId && findBlock(blocks, afterId)) {
    return mapListOf(blocks, afterId, (list) => {
      const i = list.findIndex((b) => b.id === afterId);
      return [...list.slice(0, i + 1), block, ...list.slice(i + 1)];
    });
  }
  return [...blocks, block];
}

export function insertIntoColumn(blocks, columnsId, columnIndex, block) {
  return updateBlock(blocks, columnsId, (b) => ({
    ...b,
    props: {
      ...b.props,
      columns: b.props.columns.map((c, i) => (i === columnIndex ? { ...c, blocks: [...(c.blocks || []), block] } : c)),
    },
  }));
}

/** Deep copy with fresh ids (duplicate). */
export function cloneBlock(block) {
  const copy = JSON.parse(JSON.stringify(block));
  const reid = (b) => {
    b.id = newId();
    if (b.type === 'columns') b.props.columns.forEach((c) => (c.blocks || []).forEach(reid));
  };
  reid(copy);
  return copy;
}
