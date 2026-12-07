<template>
  <div class="panel">
    <i class="corner tl" /><i class="corner tr" /><i class="corner bl" /><i class="corner br" />
    <div class="head" v-if="title">
      <span class="mark"><b /><b /><b /></span>
      <span class="title">{{ title }}</span>
      <span class="sub" v-if="sub">{{ sub }}</span>
      <div class="extra"><slot name="extra" /></div>
      <span class="underline"><span class="light" /></span>
    </div>
    <div class="body"><slot /></div>
  </div>
</template>

<script setup>
defineProps({ title: String, sub: String })
</script>

<style scoped>
.panel {
  position: relative;
  display: flex;
  flex-direction: column;
  background:
    linear-gradient(180deg, rgba(12, 48, 98, 0.5) 0%, rgba(6, 24, 52, 0.38) 100%);
  border: 1px solid var(--line);
  box-shadow: inset 0 0 36px rgba(30, 120, 255, 0.1);
  backdrop-filter: blur(2px);
}
.corner {
  position: absolute;
  width: 14px;
  height: 14px;
  border-color: var(--cyan);
  border-style: solid;
  border-width: 0;
  filter: drop-shadow(0 0 4px rgba(34, 228, 255, 0.8));
}
.tl { left: -1px; top: -1px; border-left-width: 2px; border-top-width: 2px; }
.tr { right: -1px; top: -1px; border-right-width: 2px; border-top-width: 2px; }
.bl { left: -1px; bottom: -1px; border-left-width: 2px; border-bottom-width: 2px; }
.br { right: -1px; bottom: -1px; border-right-width: 2px; border-bottom-width: 2px; }

.head {
  position: relative;
  flex: none;
  height: 42px;
  display: flex;
  align-items: center;
  padding: 0 14px 0 12px;
  background: linear-gradient(90deg, rgba(34, 228, 255, 0.2) 0%, rgba(34, 228, 255, 0.04) 55%, transparent 100%);
}
.mark { display: flex; gap: 3px; margin-right: 10px; }
.mark b {
  width: 4px;
  height: 14px;
  background: var(--cyan);
  transform: skewX(-24deg);
  box-shadow: 0 0 6px var(--cyan);
}
.mark b:nth-child(2) { opacity: 0.6; }
.mark b:nth-child(3) { opacity: 0.3; }
.title {
  font-family: var(--title);
  font-size: 19px;
  font-weight: 600;
  letter-spacing: 2px;
  color: #eaf6ff;
  text-shadow: 0 0 10px rgba(34, 228, 255, 0.55);
}
.sub { margin-left: 10px; font-size: 13px; color: var(--text-dim); }
.extra { margin-left: auto; display: flex; align-items: center; }
.underline {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 1px;
  overflow: hidden;
  background: linear-gradient(90deg, rgba(34, 228, 255, 0.7), rgba(34, 228, 255, 0.08));
}
.light {
  position: absolute;
  top: 0;
  left: 0;
  width: 25%;
  height: 1px;
  background: linear-gradient(90deg, transparent, #bff7ff, transparent);
  animation: sweep 5s linear infinite;
}
.body { position: relative; flex: 1; min-height: 0; }
</style>
