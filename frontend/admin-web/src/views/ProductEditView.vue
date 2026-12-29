<script setup lang="ts">
import type { Category, EditableProduct } from "@shop/shared";
import { computed, onMounted, reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useApi, type StockLevel } from "../services/api";
import { ApiError, errorMessage } from "../services/http";
import {
  activeCredit,
  emptyForm,
  errorsFromViolations,
  formFromProduct,
  slugify,
  toProductInput,
  validateForm,
  type FormErrors,
} from "../utils/product-form";

const api = useApi();
const route = useRoute();
const router = useRouter();

const productId = computed(() => (route.name === "product-edit" ? String(route.params.id) : null));
const product = ref<EditableProduct | null>(null);
const categories = ref<Category[]>([]);
const form = reactive(emptyForm());
const errors = ref<FormErrors>({});
const loading = ref(true);
const saving = ref(false);
const message = ref("");
const failure = ref("");
const slugTouched = ref(false);

const onHand = ref<number | null>(null);
const stock = ref<StockLevel | null>(null);
const stockMessage = ref("");
const stockError = ref("");
const stockLoadError = ref("");
const savingStock = ref(false);

/** On failure the last level stays, so a save based on it is still checked by the service. */
const loadStock = async (id: string) => {
  stockLoadError.value = "";
  try {
    stock.value = await api.stock.get(id);
  } catch (error) {
    stockLoadError.value = errorMessage(error);
  }
};

onMounted(async () => {
  try {
    categories.value = await api.catalog.categories();
    if (productId.value) {
      product.value = await api.catalog.product(productId.value);
      if (!product.value) {
        failure.value = "This product does not exist.";
        return;
      }
      Object.assign(form, formFromProduct(product.value));
      slugTouched.value = true;
      await loadStock(product.value.id);
    }
  } catch (error) {
    failure.value = errorMessage(error);
  } finally {
    loading.value = false;
  }
});

const onNameInput = () => {
  if (!slugTouched.value) form.slug = slugify(form.name);
};

const FIX_FIELDS = "Fix the highlighted fields.";

/** Shows a refused save, next to the fields it is about when the service names them. */
const showFailure = (error: unknown) => {
  const violations = error instanceof ApiError ? (error.problem.violations ?? []) : [];
  if (violations.length === 0) {
    failure.value = errorMessage(error);
    return;
  }
  const refused = errorsFromViolations(form, violations);
  errors.value = refused.errors;
  const highlighted = Object.keys(refused.errors).length > 0 ? [FIX_FIELDS] : [];
  const other = refused.other.length > 0 ? [`The server refused ${refused.other.join("; ")}.`] : [];
  failure.value = [...highlighted, ...other].join(" ");
};

const save = async () => {
  message.value = "";
  failure.value = "";
  errors.value = validateForm(form);
  if (Object.keys(errors.value).length > 0) {
    failure.value = FIX_FIELDS;
    return;
  }
  saving.value = true;
  try {
    const input = toProductInput(form);
    if (product.value) {
      product.value = await api.catalog.update(product.value.id, input, product.value.version);
      message.value = "Product saved.";
    } else {
      const created = await api.catalog.create(input);
      await router.replace(`/products/${created.id}`);
      product.value = created;
      message.value = "Product created. Set its stock below.";
      await loadStock(created.id);
    }
  } catch (error) {
    showFailure(error);
  } finally {
    saving.value = false;
  }
};

const saveStock = async () => {
  stockMessage.value = "";
  stockError.value = "";
  const current = stock.value;
  if (!current || savingStock.value) return;
  if (onHand.value === null || !Number.isInteger(onHand.value) || onHand.value < 0) {
    stockError.value = "Enter a whole number of 0 or more.";
    return;
  }
  savingStock.value = true;
  try {
    stock.value = await api.stock.set(current.productId, onHand.value, current.onHand);
    stockMessage.value = `Stock saved: ${stock.value.available} available to sell.`;
  } catch (error) {
    stockError.value = errorMessage(error);
    if (error instanceof ApiError && error.status === 409) await loadStock(current.productId);
  } finally {
    savingStock.value = false;
  }
};

const addAttribute = () => form.attributes.push({ name: "", value: "" });
const removeAttribute = (index: number) => form.attributes.splice(index, 1);
const heading = computed(() => (productId.value ? `Edit ${product.value?.name ?? "product"}` : "New product"));
const submitLabel = computed(() => {
  if (saving.value) return "Saving…";
  return productId.value ? "Save product" : "Create product";
});

const describedBy = (field: keyof FormErrors) => (errors.value[field] ? `${field}-error` : undefined);
</script>

<template>
  <section>
    <RouterLink to="/products" class="back-link">← All products</RouterLink>
    <h1>{{ heading }}</h1>
    <p v-if="loading" role="status">Loading…</p>
    <template v-else>
      <form class="panel form" novalidate @submit.prevent="save">
        <div class="grid-2">
          <div class="field">
            <label for="name">Name</label>
            <input id="name" v-model="form.name" :aria-invalid="!!errors.name" :aria-describedby="describedBy('name')" @input="onNameInput" />
            <p v-if="errors.name" id="name-error" class="field-error">{{ errors.name }}</p>
          </div>
          <div class="field">
            <label for="slug">URL slug</label>
            <input id="slug" v-model="form.slug" :aria-invalid="!!errors.slug" :aria-describedby="describedBy('slug')" @input="slugTouched = true" />
            <p v-if="errors.slug" id="slug-error" class="field-error">{{ errors.slug }}</p>
          </div>
          <div class="field">
            <label for="sku">Article number (SKU)</label>
            <input id="sku" v-model="form.sku" :aria-invalid="!!errors.sku" :aria-describedby="describedBy('sku')" />
            <p v-if="errors.sku" id="sku-error" class="field-error">{{ errors.sku }}</p>
          </div>
          <div class="field">
            <label for="price">Price (SEK, incl. VAT)</label>
            <input id="price" v-model="form.price" inputmode="decimal" :aria-invalid="!!errors.price" :aria-describedby="describedBy('price')" />
            <p v-if="errors.price" id="price-error" class="field-error">{{ errors.price }}</p>
          </div>
        </div>
        <div class="field">
          <label for="description">Description</label>
          <textarea id="description" v-model="form.description" rows="4" :aria-invalid="!!errors.description" :aria-describedby="describedBy('description')" />
          <p v-if="errors.description" id="description-error" class="field-error">{{ errors.description }}</p>
        </div>
        <fieldset class="field" :aria-describedby="describedBy('categorySlugs')">
          <legend>Categories</legend>
          <label v-for="category in categories" :key="category.id" class="checkbox">
            <input v-model="form.categorySlugs" type="checkbox" :value="category.slug" />
            {{ category.name }}
          </label>
          <p v-if="errors.categorySlugs" id="categorySlugs-error" class="field-error">{{ errors.categorySlugs }}</p>
        </fieldset>
        <div class="grid-2">
          <div class="field">
            <label for="imageUrl">Image URL (optional)</label>
            <input id="imageUrl" v-model="form.imageUrl" type="url" :aria-invalid="!!errors.imageUrl" :aria-describedby="describedBy('imageUrl')" />
            <p v-if="errors.imageUrl" id="imageUrl-error" class="field-error">{{ errors.imageUrl }}</p>
            <p v-if="activeCredit(form)" class="hint">
              Photo by {{ activeCredit(form)!.creator }}, {{ activeCredit(form)!.license }}. Changing the URL removes this credit.
            </p>
          </div>
          <div class="field">
            <label for="imageAlt">Image description (alt text)</label>
            <input id="imageAlt" v-model="form.imageAlt" :aria-invalid="!!errors.imageAlt" :aria-describedby="describedBy('imageAlt')" />
            <p v-if="errors.imageAlt" id="imageAlt-error" class="field-error">{{ errors.imageAlt }}</p>
          </div>
        </div>
        <p v-if="form.otherImages.length > 0" class="hint">
          More photos on this product: {{ form.otherImages.length }}. Saving keeps them. If you clear the image URL, the next photo becomes the main one.
        </p>
        <fieldset class="field" :aria-describedby="describedBy('attributes')">
          <legend>Attributes</legend>
          <div v-for="(attribute, index) in form.attributes" :key="index" class="attribute-row">
            <label :for="`attr-name-${index}`" class="visually-hidden">Attribute {{ index + 1 }} name</label>
            <input :id="`attr-name-${index}`" v-model="attribute.name" placeholder="Name, e.g. Size" />
            <label :for="`attr-value-${index}`" class="visually-hidden">Attribute {{ index + 1 }} value</label>
            <input :id="`attr-value-${index}`" v-model="attribute.value" placeholder="Value, e.g. 28 cm" />
            <button type="button" class="link-button" @click="removeAttribute(index)">
              Remove<span class="visually-hidden"> attribute {{ index + 1 }}</span>
            </button>
          </div>
          <button type="button" class="button button-secondary button-small" @click="addAttribute">Add attribute</button>
          <p v-if="errors.attributes" id="attributes-error" class="field-error">{{ errors.attributes }}</p>
        </fieldset>

        <p v-if="failure" class="alert alert-danger" role="alert">{{ failure }}</p>
        <p v-if="message" class="alert alert-success" role="status">{{ message }}</p>
        <button type="submit" class="button" :disabled="saving || (!!productId && !product)">{{ submitLabel }}</button>
      </form>

      <form v-if="product" class="panel form" novalidate @submit.prevent="saveStock">
        <h2 class="subheading">Stock</h2>
        <p v-if="stock">
          On hand: <strong>{{ stock.onHand }}</strong>. Reserved by unpaid orders: <strong>{{ stock.reserved }}</strong>.
          Available to sell: <strong>{{ stock.available }}</strong>.
        </p>
        <p v-if="stockLoadError" class="alert alert-danger" role="alert">
          Could not load the current stock: {{ stockLoadError }}
          <button type="button" class="link-button" @click="loadStock(product.id)">Try again</button>
        </p>
        <p>
          Count the units in the warehouse. Include units reserved by unpaid orders: they are subtracted for you.
          Leave out units that are already paid for but not yet shipped.
        </p>
        <div class="field narrow-field">
          <label for="onHand">Units on hand in the warehouse</label>
          <input id="onHand" v-model.number="onHand" type="number" min="0" step="1" inputmode="numeric" :aria-describedby="stockError ? 'onHand-error' : undefined" />
          <p v-if="stockError" id="onHand-error" class="field-error" role="alert">{{ stockError }}</p>
        </div>
        <p v-if="stockMessage" class="alert alert-success" role="status">{{ stockMessage }}</p>
        <button type="submit" class="button" :disabled="!stock || savingStock">Update stock</button>
      </form>
    </template>
  </section>
</template>
