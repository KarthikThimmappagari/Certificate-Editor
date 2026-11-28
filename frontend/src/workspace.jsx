import { createContext, useContext } from 'react';

/** The current workspace: { id, name, role, permissions, branding, ..., api, reload }. */
export const WorkspaceContext = createContext(null);
export const useWorkspace = () => useContext(WorkspaceContext);
export const can = (ws, perm) => !!ws?.permissions?.includes(perm);
