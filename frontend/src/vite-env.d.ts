/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** `classic` keeps the previous engineer screen at /engineer (rollback); anything else enables Cobalt. */
  readonly VITE_ENGINEER_UI?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
