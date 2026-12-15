<script setup lang="ts">
import { onMounted, ref } from "vue";
import { useRouter } from "vue-router";
import { useAuthStore } from "../stores/auth";

const auth = useAuthStore();
const router = useRouter();
const failed = ref(false);

onMounted(async () => {
  try {
    await router.replace(await auth.completeSignIn());
  } catch {
    failed.value = true;
  }
});
</script>

<template>
  <section class="panel narrow">
    <template v-if="failed">
      <h1>Sign-in failed</h1>
      <p>The sign-in link expired or was already used.</p>
      <button type="button" class="button" @click="auth.signIn('/')">Try again</button>
    </template>
    <p v-else role="status">Signing you in…</p>
  </section>
</template>
