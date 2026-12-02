<template>
  <div class="frame">
    <div class="scene" :style="{ filter: sceneFilter }">
      <div class="wall"></div>
      <div class="floor"></div>
      <div
        v-for="item in placed"
        :key="item.id"
        class="exhibit"
        :class="{ active: item.id === activeId }"
        :style="item.style"
      >
        <div class="vitrine"></div>
        <div class="object"></div>
        <div class="plaque">{{ item.name }}</div>
      </div>
      <div class="crowd" :style="{ opacity: Math.min(1, personRatio * 1.15) }">
        <span v-for="n in 6" :key="n" :style="personStyle(n)"></span>
      </div>
      <div class="glare" :style="{ opacity: glare * 0.9 }"></div>
    </div>
    <div class="hud">
      <i class="corner tl"></i>
      <i class="corner tr"></i>
      <i class="corner bl"></i>
      <i class="corner br"></i>
      <div class="reticle"></div>
      <div class="caption">眼镜取景 · 不使用蓝牙</div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  artifacts: { type: Array, default: () => [] },
  pose: { type: Object, required: true },
  brightness: { type: Number, default: 0.58 },
  colorCast: { type: Number, default: 0.06 },
  personRatio: { type: Number, default: 0 },
  glare: { type: Number, default: 0 },
  blur: { type: Number, default: 0 },
  activeId: { type: String, default: '' }
})

const sceneFilter = computed(() => {
  const bright = 0.42 + props.brightness * 1.05
  const sepia = Math.min(0.85, props.colorCast)
  return `brightness(${bright}) sepia(${sepia}) blur(${props.blur * 2.6}px)`
})

const placed = computed(() => props.artifacts.map((item) => {
  const dx = item.x - props.pose.x
  const dy = item.y - props.pose.y
  const forward = dx * Math.cos(props.pose.yaw) + dy * Math.sin(props.pose.yaw)
  const right = -dx * Math.sin(props.pose.yaw) + dy * Math.cos(props.pose.yaw)
  const dist = Math.hypot(dx, dy)
  const angle = Math.atan2(right, forward)
  const visible = forward > 0.35 && Math.abs(angle) < 0.95 && dist < 8
  const scale = Math.max(0.42, Math.min(1.65, 2.5 / Math.max(dist, 0.7)))
  return {
    id: item.id,
    name: item.name,
    style: {
      display: visible ? 'flex' : 'none',
      left: `${50 + (angle / 0.95) * 42}%`,
      bottom: `${16 + Math.min(26, dist * 3.2)}%`,
      transform: `translateX(-50%) scale(${scale})`,
      opacity: Math.max(0.35, 1 - props.personRatio * 0.75)
    }
  }
}).filter((item) => item.style.display !== 'none'))

function personStyle(n) {
  return {
    left: `${6 + n * 14}%`,
    height: `${30 + (n % 3) * 10}%`,
    width: `${8 + (n % 2) * 3}%`
  }
}
</script>

<style scoped>
.frame {
  position: relative;
  height: 100%;
  min-height: 420px;
  border-radius: 28px;
  overflow: hidden;
  background: #070605;
  box-shadow: inset 0 0 0 1px rgba(212, 180, 131, 0.35);
}
.scene { position: absolute; inset: 0; }
.wall {
  position: absolute;
  left: 0; right: 0; top: 0; height: 58%;
  background:
    linear-gradient(180deg, rgba(0, 0, 0, 0.28), transparent 30%),
    linear-gradient(90deg, #2a241c, #4a3d30 48%, #2a241c);
}
.floor {
  position: absolute;
  left: -10%; right: -10%; bottom: 0; height: 48%;
  background: linear-gradient(180deg, #6a5844, #241c15);
  clip-path: polygon(18% 0, 82% 0, 100% 100%, 0 100%);
}
.exhibit {
  position: absolute;
  width: 92px;
  flex-direction: column;
  align-items: center;
  z-index: 2;
}
.vitrine {
  width: 74px;
  height: 86px;
  border: 1px solid rgba(232, 214, 176, 0.55);
  background: linear-gradient(180deg, rgba(255, 248, 230, 0.16), rgba(255, 248, 230, 0.02));
  box-shadow: 0 16px 24px rgba(0, 0, 0, 0.28);
}
.object {
  position: absolute;
  top: 18px;
  width: 28px;
  height: 36px;
  border-radius: 40% 40% 8px 8px;
  background: linear-gradient(180deg, #e6d2a4, #8d6a3a);
}
.exhibit.active .vitrine { box-shadow: 0 0 0 2px #f0d7a2, 0 16px 24px rgba(0, 0, 0, 0.28); }
.plaque {
  margin-top: 6px;
  max-width: 120px;
  padding: 2px 6px;
  background: rgba(18, 14, 10, 0.72);
  color: #f6edd9;
  font-size: 12px;
  text-align: center;
}
.crowd { position: absolute; inset: 0; z-index: 3; pointer-events: none; }
.crowd span {
  position: absolute;
  bottom: 0;
  border-radius: 40px 40px 6px 6px;
  background: rgba(8, 6, 5, 0.78);
}
.glare {
  position: absolute;
  inset: 0;
  z-index: 4;
  background: radial-gradient(circle at 70% 30%, rgba(255, 255, 255, 0.85), transparent 42%);
  pointer-events: none;
}
.hud { position: absolute; inset: 0; z-index: 5; pointer-events: none; }
.corner { position: absolute; width: 28px; height: 28px; border: 2px solid rgba(240, 215, 162, 0.9); }
.tl { top: 16px; left: 16px; border-right: 0; border-bottom: 0; }
.tr { top: 16px; right: 16px; border-left: 0; border-bottom: 0; }
.bl { bottom: 16px; left: 16px; border-right: 0; border-top: 0; }
.br { bottom: 16px; right: 16px; border-left: 0; border-top: 0; }
.reticle {
  position: absolute;
  left: 50%; top: 46%;
  width: 18px; height: 18px;
  transform: translate(-50%, -50%);
  border: 1px solid rgba(240, 215, 162, 0.85);
  border-radius: 50%;
}
.reticle::after {
  content: "";
  position: absolute;
  left: 50%; top: 50%;
  width: 4px; height: 4px;
  transform: translate(-50%, -50%);
  background: #f0d7a2;
  border-radius: 50%;
}
.caption {
  position: absolute;
  left: 22px; bottom: 18px;
  color: rgba(243, 234, 216, 0.8);
  font-size: 12px;
  letter-spacing: 0.08em;
}
</style>
