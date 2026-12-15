<script setup lang="ts">
import { useAuthStore } from "../stores/auth";

const auth = useAuthStore();
</script>

<template>
  <section class="panel narrow">
    <h1>No access</h1>
    <p>Your account ({{ auth.user?.email ?? "signed out" }}) does not have a role for this page. Ask an admin for access.</p>
    <button v-if="auth.user" type="button" class="button button-secondary" @click="auth.signOut()">Sign in as someone else</button>
  </section>
</template>
