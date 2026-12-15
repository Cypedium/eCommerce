/**
 * Builds src/data/product-images.json: openly licensed photos from Openverse (https://openverse.org)
 * for the product types in src/catalog-data.ts. Two steps, because a person has to look at the photos:
 *
 *   node scripts/build-image-manifest.ts search   # cache candidate photos per type in .cache/openverse/
 *   (look at the candidates and put the chosen Openverse IDs in src/data/image-picks.json)
 *   node scripts/build-image-manifest.ts build    # write src/data/product-images.json from the picks
 *
 * Only CC0, public domain and CC BY photos are used. The credit for each is stored so the
 * storefront can show it. Commit image-picks.json and product-images.json, not the cache.
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { PRODUCT_TYPES } from "../src/catalog-data.ts";
import type { ImageManifest, ManifestImage } from "../src/images.ts";

const API = "https://api.openverse.org/v1/images/";
const PAGE_SIZE = 20; // the maximum for anonymous clients
const PAGES = 2;
// Anonymous Openverse clients are rate limited; stay well under the burst limit.
const DELAY_MS = 4000;
// A shop page should show the product, not people, events or museum pieces.
const EXCLUDED =
  /\b(refugee|protest|girl|boy|man|men|woman|women|lad(y|ies)|child(ren)?|kids?|baby|army|soldiers?|election|war|police|portrait|selfie|museum|painting|circa|century|BCE|festival|park|nude|drunk|broken|dirty|apocalypse|vector)\b/i;

const CACHE_DIR = new URL("../.cache/openverse/", import.meta.url);
const PICKS = new URL("../src/data/image-picks.json", import.meta.url);
const OUTPUT = new URL("../src/data/product-images.json", import.meta.url);

export interface Candidate {
  id: string;
  title: string;
  creator: string;
  license: string;
  license_version: string | null;
  license_url: string;
  foreign_landing_url: string;
  thumbnail: string;
  url: string;
  source: string;
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));
const cleanTitle = (title: string | null): string => (title ?? "").replace(/<[^>]*>/g, "").replace(/\s+/g, " ").trim();
const cacheFile = (key: string) => new URL(`${key}.json`, CACHE_DIR);

const searchPage = async (query: string, page: number): Promise<Candidate[]> => {
  const url = new URL(API);
  url.search = new URLSearchParams({
    q: query,
    license: "cc0,pdm,by",
    mature: "false",
    page_size: String(PAGE_SIZE),
    page: String(page),
  }).toString();
  const response = await fetch(url, { headers: { "user-agent": "ecommerce-mock-api-image-manifest" } });
  if (!response.ok) throw new Error(`Openverse answered ${response.status} for "${query}" page ${page}`);
  return ((await response.json()) as { results: Candidate[] }).results;
};

const search = async (): Promise<void> => {
  mkdirSync(CACHE_DIR, { recursive: true });
  let first = true;
  for (const type of PRODUCT_TYPES) {
    if (existsSync(cacheFile(type.key))) continue;
    const found: Candidate[] = [];
    for (let page = 1; page <= PAGES; page += 1) {
      if (!first) await sleep(DELAY_MS);
      first = false;
      found.push(...(await searchPage(type.imageQuery, page)));
    }
    const candidates = found
      .map((result) => ({ ...result, title: cleanTitle(result.title), creator: (result.creator ?? "").trim() }))
      .filter((result) => result.creator && result.thumbnail && result.foreign_landing_url && !EXCLUDED.test(result.title));
    writeFileSync(cacheFile(type.key), JSON.stringify(candidates, null, 2));
    console.log(`${type.key}: ${candidates.length} candidates`);
  }
};

const licenseLabel = (candidate: Candidate): string => {
  if (candidate.license === "pdm") return "Public domain";
  const version = candidate.license_version ? ` ${candidate.license_version}` : "";
  return candidate.license === "cc0" ? `CC0${version}` : `CC ${candidate.license.toUpperCase()}${version}`;
};

const build = (): void => {
  const picks = JSON.parse(readFileSync(PICKS, "utf8")) as Record<string, string[]>;
  const manifest: ImageManifest = {};
  for (const type of PRODUCT_TYPES) {
    const ids = picks[type.key];
    if (!ids || ids.length === 0) throw new Error(`No picks for ${type.key} in image-picks.json`);
    const candidates = JSON.parse(readFileSync(cacheFile(type.key), "utf8")) as Candidate[];
    manifest[type.key] = ids.map((id): ManifestImage => {
      const candidate = candidates.find((entry) => entry.id === id);
      if (!candidate) throw new Error(`Pick ${id} for ${type.key} is not in the cache; run "search" first`);
      return {
        openverseId: candidate.id,
        title: candidate.title,
        creator: candidate.creator,
        license: licenseLabel(candidate),
        licenseUrl: candidate.license_url,
        sourceUrl: candidate.foreign_landing_url,
        thumbnailUrl: candidate.thumbnail,
      };
    });
  }
  writeFileSync(OUTPUT, `${JSON.stringify(manifest, null, 2)}\n`);
  console.log(`Wrote photos for ${Object.keys(manifest).length} product types`);
};

const command = process.argv[2];
if (command === "search") await search();
else if (command === "build") build();
else {
  console.error('Usage: node scripts/build-image-manifest.ts search|build');
  process.exitCode = 1;
}
