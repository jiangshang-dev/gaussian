<template>
  <section class="panel">
    <header>
      <span class="serif">定位结果</span>
      <a-tag v-if="result" :color="color">{{ label }}</a-tag>
    </header>
    <a-empty v-if="!result" description="打开摄像头，看一眼眼前的画面" />
    <template v-else>
      <p class="advice">{{ result.advice }}</p>
      <div class="coords" :class="{ unknown: !known }">
        <em>{{ known ? '地图坐标' : '地图坐标未知' }}</em>
        <strong v-if="known">x {{ coord.x }} m · y {{ coord.y }} m · {{ coord.yawDeg }}°</strong>
        <strong v-else>这帧没有坐标</strong>
      </div>
      <div class="metrics">
        <div>
          <em>展厅</em>
          <strong>{{ result.hallName || '未定位' }}</strong>
        </div>
        <div>
          <em>置信度</em>
          <strong>{{ percent(result.confidence) }}</strong>
        </div>
        <div>
          <em>x</em>
          <strong>{{ known ? coord.x + ' m' : '未知' }}</strong>
        </div>
        <div>
          <em>y</em>
          <strong>{{ known ? coord.y + ' m' : '未知' }}</strong>
        </div>
        <div>
          <em>朝向</em>
          <strong>{{ known ? coord.yawDeg + '°' : '未知' }}</strong>
        </div>
        <div>
          <em>位置误差</em>
          <strong>{{ result.positionError == null ? '—' : result.positionError + ' m' }}</strong>
        </div>
      </div>
      <a-progress :percent="Math.round((result.confidence || 0) * 100)" :show-info="false" stroke-color="#d4b483" />
      <article v-if="result.artifact" class="card" :class="{ blocked: result.artifact.occluded }">
        <div class="era">{{ result.artifact.era }}</div>
        <h3 class="serif">{{ result.artifact.name }}</h3>
        <p>{{ result.artifact.summary }}</p>
        <div class="meta">约 {{ result.artifact.distance }} 米 · {{ result.artifact.occluded ? '部分被挡住' : '视锥内可见' }}</div>
      </article>
      <div v-if="result.strategy" class="weights">
        <span>颜色 {{ result.strategy.appearanceWeight }}</span>
        <span>结构 {{ result.strategy.structureWeight }}</span>
        <span>光照惩罚 {{ result.strategy.lightingPenalty }}</span>
        <span>稳定区域 {{ (result.strategy.staticRegions || []).join('、') }}</span>
      </div>
      <ol class="stages">
        <li v-for="stage in result.stages || []" :key="stage.key">
          <b>{{ stage.title }}</b>
          <span>{{ stage.detail }}</span>
        </li>
      </ol>
    </template>
  </section>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  result: { type: Object, default: null }
})

const color = computed(() => {
  if (!props.result) return 'default'
  if (props.result.status === 'OK') return 'green'
  if (props.result.status === 'DEGRADED') return 'gold'
  return 'red'
})

const label = computed(() => {
  if (!props.result) return ''
  if (props.result.status === 'OK') return '定位成功'
  if (props.result.status === 'DEGRADED') return '降级可用'
  return '失定位'
})

const coord = computed(() => props.result && props.result.coordinates ? props.result.coordinates : null)
const known = computed(() => !!(coord.value && coord.value.known))

function percent(value) {
  if (value == null) return '—'
  return Math.round(value * 100) + '%'
}
</script>

<style scoped>
.panel { min-height: 0; overflow: auto; padding-right: 4px; }
header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.advice { margin: 0 0 12px; line-height: 1.6; color: #f6edd9; }
.coords { margin-bottom: 10px; padding: 10px 12px; background: rgba(212, 180, 131, 0.12); border: 1px solid rgba(212, 180, 131, 0.35); }
.coords.unknown { background: rgba(255, 255, 255, 0.03); }
.coords em { display: block; font-style: normal; font-size: 12px; color: #e7c27a; }
.coords strong { font-size: 16px; }
.metrics { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-bottom: 8px; }
.metrics div { background: rgba(255, 255, 255, 0.03); border: 1px solid rgba(212, 180, 131, 0.16); padding: 8px 10px; }
.metrics em { display: block; font-style: normal; color: rgba(243, 234, 216, 0.55); font-size: 12px; }
.metrics strong { font-size: 16px; }
.card { margin: 14px 0; padding: 12px 14px; background: #f4ecdf; color: #2a2118; }
.card.blocked { box-shadow: inset 4px 0 0 #a15c32; }
.era { font-size: 12px; letter-spacing: 0.08em; }
h3 { margin: 4px 0 8px; font-size: 22px; font-weight: 600; }
.card p { margin: 0; line-height: 1.65; font-size: 13px; }
.meta { margin-top: 8px; font-size: 12px; color: #6d5b45; }
.weights { display: flex; flex-wrap: wrap; gap: 6px; margin: 8px 0 12px; }
.weights span { font-size: 12px; padding: 3px 8px; border: 1px solid rgba(212, 180, 131, 0.3); color: #e7d7b8; }
.stages { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 10px; }
.stages li { display: flex; flex-direction: column; gap: 2px; }
.stages b { color: #e7c27a; font-weight: 600; }
.stages span { color: rgba(243, 234, 216, 0.78); font-size: 13px; line-height: 1.55; }
</style>
