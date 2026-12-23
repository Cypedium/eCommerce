/**
 * Runtime configuration, read from /config.json at startup. The container writes that file from
 * environment variables, so one image runs in every environment (nothing is baked into the build).
 */
export interface AppConfig {
  apiBaseUrl: string;
  catalogGraphqlUrl: string;
  oidcAuthority: string;
  oidcClientId: string;
  /** Optional. Warehouse staff sign in on the storefront and return there after signing out. */
  storefrontUrl?: string;
}

const REQUIRED: (keyof AppConfig)[] = ["apiBaseUrl", "catalogGraphqlUrl", "oidcAuthority", "oidcClientId"];

export const parseConfig = (value: unknown): AppConfig => {
  const raw = (value ?? {}) as Record<string, unknown>;
  const missing = REQUIRED.filter((key) => typeof raw[key] !== "string" || raw[key] === "");
  if (missing.length > 0) throw new Error(`config.json is missing: ${missing.join(", ")}`);
  const config = Object.fromEntries(REQUIRED.map((key) => [key, String(raw[key]).replace(/\/$/, "")])) as unknown as AppConfig;
  if (typeof raw.storefrontUrl === "string" && raw.storefrontUrl !== "") config.storefrontUrl = raw.storefrontUrl.replace(/\/$/, "");
  return config;
};

export const loadConfig = async (fetchImpl: typeof fetch = fetch): Promise<AppConfig> => {
  const response = await fetchImpl("/config.json", { cache: "no-store" });
  if (!response.ok) throw new Error(`Could not load /config.json (${response.status})`);
  return parseConfig(await response.json());
};
