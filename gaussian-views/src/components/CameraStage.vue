<template>
  <div class="frame">
    <video ref="video" autoplay playsinline muted></video>
    <img v-if="still" ref="stillImage" class="still" :src="still" alt="上传的展厅照片" @click="onStillClick" />
    <div v-if="!ready && !still" class="empty">
      <p class="serif">眼镜看的就是摄像头里的画面</p>
      <p>人走到哪，画面就到哪。不需要点前后左右。</p>
    </div>
    <div class="hud">
      <i class="corner tl"></i>
      <i class="corner tr"></i>
      <i class="corner bl"></i>
      <i class="corner br"></i>
      <div v-if="!still" class="reticle"></div>
      <div v-if="mark" class="mark" :style="{ left: mark.left + 'px', top: mark.top + 'px' }">{{ mark.text }}</div>
      <div class="chip">{{ chip }}</div>
      <p v-if="caption" class="caption">{{ caption }}</p>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'

defineProps({
  ready: { type: Boolean, default: false },
  still: { type: String, default: '' },
  mark: { type: Object, default: null },
  chip: { type: String, default: '等待摄像头' },
  caption: { type: String, default: '' }
})

const emit = defineEmits(['pick'])
const video = ref(null)
const stillImage = ref(null)
let stream = null

async function start() {
  stream = await navigator.mediaDevices.getUserMedia({
    audio: false,
    video: { facingMode: 'environment', width: { ideal: 1280 }, height: { ideal: 720 } }
  })
  video.value.srcObject = stream
  await video.value.play()
}

function stop() {
  if (stream) {
    stream.getTracks().forEach((track) => track.stop())
    stream = null
  }
  if (video.value) video.value.srcObject = null
}

function onStillClick(event) {
  const img = stillImage.value
  if (!img || !img.naturalWidth) return
  const rect = img.getBoundingClientRect()
  const localX = event.clientX - rect.left
  const localY = event.clientY - rect.top
  const scale = Math.max(rect.width / img.naturalWidth, rect.height / img.naturalHeight)
  const pixelX = (localX + (img.naturalWidth * scale - rect.width) / 2) / scale
  const pixelY = (localY + (img.naturalHeight * scale - rect.height) / 2) / scale
  emit('pick', { pixelX, pixelY, localX, localY })
}

function capture() {
  const el = video.value
  if (!el || !el.videoWidth) return Promise.reject(new Error('摄像头还没有画面'))
  const width = 640
  const height = Math.max(1, Math.round(el.videoHeight * (width / el.videoWidth)))
  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  canvas.getContext('2d').drawImage(el, 0, 0, width, height)
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => blob ? resolve(blob) : reject(new Error('画面截取失败')), 'image/jpeg', 0.72)
  })
}

defineExpose({ start, stop, capture })
</script>

<style scoped>
.frame {
  position: relative;
  height: 100%;
  min-height: 460px;
  border-radius: 28px;
  overflow: hidden;
  background: #070605;
  box-shadow: inset 0 0 0 1px rgba(212, 180, 131, 0.35);
}
video, .still { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; background: #111; }
.still { cursor: crosshair; }
.mark {
  position: absolute;
  z-index: 3;
  transform: translate(-50%, calc(-100% - 10px));
  padding: 4px 8px;
  background: rgba(12, 10, 8, 0.86);
  color: #f6edd9;
  font-size: 13px;
  white-space: nowrap;
  pointer-events: none;
}
.mark::after {
  content: "";
  position: absolute;
  left: 50%;
  bottom: -11px;
  width: 8px;
  height: 8px;
  border: 2px solid #e7c27a;
  border-radius: 50%;
  transform: translateX(-50%);
}
.empty {
  position: absolute;
  inset: 0;
  z-index: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 24px;
  text-align: center;
  background:
    radial-gradient(500px 220px at 50% 40%, rgba(212, 180, 131, 0.16), transparent 70%),
    #14110e;
}
.empty p { margin: 0; color: rgba(243, 234, 216, 0.78); }
.serif { font-family: "Songti SC", "Noto Serif SC", serif; font-size: 28px; color: #f6edd9; }
.hud { position: absolute; inset: 0; z-index: 2; pointer-events: none; }
.corner { position: absolute; width: 28px; height: 28px; border: 2px solid rgba(240, 215, 162, 0.9); }
.tl { top: 16px; left: 16px; border-right: 0; border-bottom: 0; }
.tr { top: 16px; right: 16px; border-left: 0; border-bottom: 0; }
.bl { bottom: 16px; left: 16px; border-right: 0; border-top: 0; }
.br { bottom: 16px; right: 16px; border-left: 0; border-top: 0; }
.reticle {
  position: absolute;
  left: 50%; top: 46%;
  width: 22px; height: 22px;
  transform: translate(-50%, -50%);
  border: 1px solid rgba(240, 215, 162, 0.9);
  border-radius: 50%;
}
.chip {
  position: absolute;
  top: 18px;
  left: 50%;
  transform: translateX(-50%);
  padding: 4px 12px;
  background: rgba(12, 10, 8, 0.72);
  color: #f6edd9;
  font-size: 13px;
  letter-spacing: 0.04em;
}
.caption {
  position: absolute;
  left: 24px; right: 24px; bottom: 22px;
  margin: 0;
  padding: 10px 14px;
  background: rgba(12, 10, 8, 0.72);
  color: #f6edd9;
  line-height: 1.6;
  font-size: 15px;
}
</style>
