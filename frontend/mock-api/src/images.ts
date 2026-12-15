import type { ImageCredit } from "@shop/shared";

/** One openly licensed photo from Openverse, with what is needed to credit it. */
export interface ManifestImage extends ImageCredit {
  openverseId: string;
  title: string;
  /** Resized copy served by Openverse; the mock API downloads and caches it. */
  thumbnailUrl: string;
}

/** Photos per product type key (src/catalog-data.ts). */
export type ImageManifest = Record<string, ManifestImage[]>;
