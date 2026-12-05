import { createApp } from "vue";
import App from "./App.vue";
import { createAppRouter } from "./router";
import { initTheme } from "./lib/theme";
import "./style.css";

initTheme();
createApp(App).use(createAppRouter()).mount("#app");
