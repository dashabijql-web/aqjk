<template>
  <div v-if="alarm.report" class="report">
    <p><span>原因</span>{{ alarm.report.reason || '未收到' }}</p>
    <p><span>处置</span>{{ alarm.report.handle || '未收到' }}</p>
    <small>{{ alarm.repeatCount > 1 || alarm.companions?.length ? '主记录 · ' : '' }}矿方填报 {{ alarm.report.enteredAt || '' }}</small>
  </div>
  <div v-else-if="alarm.source === 'MINE'" class="pending">暂未收到矿方原因及处置</div>
</template>
<script setup>
defineProps({ alarm: { type: Object, required: true } })
</script>
<style scoped>
.report, .pending { margin-top: 11px; font-size: 16px; line-height: 1.6; color: #a1b5ce; font-weight: normal; }
.report { border-top: 1px solid #96adc92b; padding-top: 9px; }
.report p { display: grid; grid-template-columns: 52px minmax(0, 1fr); color: #e2ebfb; overflow-wrap: anywhere; white-space: pre-wrap; }
.report span { color: #9eb9d8; }
.report small { font-size: 14px; }
</style>
