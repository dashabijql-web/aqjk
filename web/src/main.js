import { createApp } from 'vue'
import { loadFonts } from './config/fonts'
import './styles/global.css'
import App from './App.vue'

loadFonts().then(() => createApp(App).mount('#app'))
