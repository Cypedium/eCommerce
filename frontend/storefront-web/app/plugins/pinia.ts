import { createPinia } from "pinia";

/** Pinia without an extra Nuxt module: one store tree per request, state handed to the client in the payload. */
export default defineNuxtPlugin({
  name: "pinia",
  setup(nuxtApp) {
    const pinia = createPinia();
    nuxtApp.vueApp.use(pinia);
    if (import.meta.server) {
      nuxtApp.hook("app:rendered", () => {
        nuxtApp.payload.pinia = pinia.state.value;
      });
    } else if (nuxtApp.payload.pinia) {
      pinia.state.value = nuxtApp.payload.pinia as typeof pinia.state.value;
    }
    return { provide: { pinia } };
  },
});
