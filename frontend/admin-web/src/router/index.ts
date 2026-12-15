import type { Role } from "@shop/shared";
import { createRouter, createWebHistory, type RouteRecordRaw } from "vue-router";
import { checkAccess, homeFor } from "../auth/roles";
import { useAuthStore } from "../stores/auth";

declare module "vue-router" {
  interface RouteMeta {
    roles?: Role[];
    title?: string;
  }
}

const ADMIN: Role[] = ["admin"];
const WAREHOUSE: Role[] = ["warehouse"];

const routes: RouteRecordRaw[] = [
  { path: "/", name: "home", component: () => import("../views/HomeView.vue"), meta: { roles: ["admin", "warehouse"] } },
  { path: "/callback", name: "callback", component: () => import("../views/CallbackView.vue"), meta: { title: "Signing in" } },
  { path: "/orders", name: "orders", component: () => import("../views/OrdersView.vue"), meta: { roles: ADMIN, title: "Orders" } },
  {
    path: "/orders/:id",
    name: "order",
    component: () => import("../views/OrderDetailView.vue"),
    meta: { roles: ADMIN, title: "Order" },
  },
  { path: "/products", name: "products", component: () => import("../views/ProductsView.vue"), meta: { roles: ADMIN, title: "Products" } },
  {
    path: "/products/new",
    name: "product-new",
    component: () => import("../views/ProductEditView.vue"),
    meta: { roles: ADMIN, title: "New product" },
  },
  {
    path: "/products/:id",
    name: "product-edit",
    component: () => import("../views/ProductEditView.vue"),
    meta: { roles: ADMIN, title: "Edit product" },
  },
  {
    path: "/warehouse",
    name: "warehouse",
    component: () => import("../views/WarehouseView.vue"),
    meta: { roles: WAREHOUSE, title: "Pick queue" },
  },
  { path: "/forbidden", name: "forbidden", component: () => import("../views/ForbiddenView.vue"), meta: { title: "No access" } },
  { path: "/:pathMatch(.*)*", name: "not-found", component: () => import("../views/NotFoundView.vue"), meta: { title: "Not found" } },
];

export const createAppRouter = () => {
  const router = createRouter({ history: createWebHistory(), routes });

  // The UI hides what a role cannot use; the services still enforce every role on the API (401/403).
  router.beforeEach(async (to) => {
    const auth = useAuthStore();
    const access = checkAccess(to.meta.roles, auth.user);
    if (access === "login") {
      await auth.signIn(to.fullPath);
      return false;
    }
    if (access === "forbidden") return { name: "forbidden" };
    if (to.name === "home") return homeFor(auth.user);
    return true;
  });

  router.afterEach((to) => {
    document.title = to.meta.title ? `${to.meta.title} · Nordic Goods admin` : "Nordic Goods admin";
  });

  return router;
};
