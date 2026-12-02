<template>
  <svg class="plan" :viewBox="`0 0 ${width} ${height}`">
    <rect :width="width" :height="height" class="paper" />
    <g v-for="hall in halls" :key="hall.id">
      <rect
        :x="hall.x0"
        :y="height - hall.y1"
        :width="hall.x1 - hall.x0"
        :height="hall.y1 - hall.y0"
        :class="hall.kind === 'hall' ? hall.id : 'corridor'"
      />
      <text :x="(hall.x0 + hall.x1) / 2" :y="height - (hall.y0 + hall.y1) / 2" class="hall-name">
        {{ hall.name }}
      </text>
    </g>
    <g v-for="item in artifacts" :key="item.id">
      <circle :cx="item.x" :cy="height - item.y" r="0.28" :class="{ hot: item.id === activeId }" />
      <text :x="item.x + 0.38" :y="height - item.y - 0.25" class="artifact-name">{{ item.name }}</text>
    </g>
    <g v-if="estimate" :transform="marker(estimate)">
      <polygon points="0.85,0 -0.5,0.38 -0.5,-0.38" class="estimate" />
    </g>
    <g v-if="truth" :transform="marker(truth)">
      <polygon points="0.85,0 -0.48,0.34 -0.48,-0.34" class="truth" />
    </g>
  </svg>
</template>

<script setup>
const props = defineProps({
  width: { type: Number, default: 28 },
  height: { type: Number, default: 21 },
  halls: { type: Array, default: () => [] },
  artifacts: { type: Array, default: () => [] },
  truth: { type: Object, default: null },
  estimate: { type: Object, default: null },
  activeId: { type: String, default: '' }
})

function marker(pose) {
  const x = pose.x
  const y = props.height - pose.y
  const deg = -pose.yaw * 180 / Math.PI
  return `translate(${x} ${y}) rotate(${deg})`
}
</script>

<style scoped>
.plan { width: 100%; height: auto; display: block; border-radius: 12px; }
.paper { fill: #2a241e; }
.bronze { fill: #8d6844; }
.painting { fill: #5d738c; }
.ceramic { fill: #4d756c; }
.corridor { fill: #3a342c; stroke: rgba(212, 180, 131, 0.35); stroke-width: 0.06; }
.hall-name { fill: #f6edd9; font-size: 0.85px; text-anchor: middle; dominant-baseline: middle; }
.artifact-name { fill: #f3ead8; font-size: 0.42px; }
circle { fill: #d4b483; }
circle.hot { fill: #fff6e4; }
.truth { fill: #f7f1e6; }
.estimate { fill: none; stroke: #e7c27a; stroke-width: 0.08; }
</style>
