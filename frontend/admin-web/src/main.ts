import { createPinia } from "pinia";
import { createApp } from "vue";
import App from "./App.vue";
import { createUserManager } from "./auth/auth";
import { loadConfig } from "./config";
import { createAppRouter } from "./router";
import { API_KEY, createApi } from "./services/api";
import { createHttp } from "./services/http";
import { useAuthStore } from "./stores/auth";
import "./styles.css";

const start = async () => {
  const config = await loadConfig();
  const app = createApp(App);
  app.use(createPinia());

  const auth = useAuthStore();
  await auth.init(createUserManager(config), { storefrontUrl: config.storefrontUrl });
  app.provide(API_KEY, createApi(config, createHttp(() => auth.accessToken())));

  app.use(createAppRouter());
  app.mount("#app");
};

start().catch((error: unknown) => {
  const root = document.getElementById("app");
  if (root) {
    root.textContent = `The admin app could not start: ${error instanceof Error ? error.message : "unknown error"}`;
  }
});
