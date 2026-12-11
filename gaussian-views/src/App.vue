<template>
  <a-config-provider :locale="zhCN" :theme="themeConfig">
    <div class="page">
      <header class="top">
        <div>
          <div class="kicker">AI Glasses</div>
          <h1 class="serif">馆内眼镜</h1>
        </div>
        <div class="status">
          <a-badge :status="online ? 'success' : 'error'" :text="online ? '服务已连接' : '服务未启动'" />
          <span>看摄像头，不点方向，不用蓝牙</span>
        </div>
      </header>

      <main>
        <aside class="dock">
          <h2>眼前</h2>
          <p class="hint">打开摄像头后，把镜头对着你正在看的东西，再点「看一眼」。戴上眼镜的人自己走到哪，画面就跟着到哪。</p>
          <div class="actions">
            <a-button v-if="!cameraOn" type="primary" block @click="openCamera">打开摄像头</a-button>
            <a-button v-else block @click="closeCamera">关闭摄像头</a-button>
            <a-button type="primary" block :disabled="!cameraOn" :loading="looking" @click="lookOnce">看一眼</a-button>
            <a-select
              v-if="registered.length"
              v-model:value="registeredName"
              :options="registeredOptions"
              placeholder="选择一张已配准的展厅照片"
            />
            <a-button block :disabled="!registeredName" :loading="locatingRegistered" @click="locateRegistered">
              给出这张照片的坐标
            </a-button>
            <a-button block :loading="uploading" @click="pickUpload">上传展厅照片</a-button>
            <input ref="fileInput" type="file" accept="image/jpeg,image/png,image/webp" hidden @change="uploadFrame" />
            <div class="row">
              <span>戴上后每隔几秒再看</span>
              <a-switch v-model:checked="autoLook" :disabled="!cameraOn" />
            </div>
          </div>
          <a-input v-model:value="question" class="ask" placeholder="问眼镜：我看着什么" @press-enter="lookOnce" />
          <div class="row">
            <a-button :disabled="!guideText" @click="play">播放讲解</a-button>
            <a-tag v-if="guideSource">{{ sourceLabel }}</a-tag>
          </div>

          <h2>已建图的展厅</h2>
          <p class="hint">{{ mapHint }}</p>
          <FloorPlan
            :width="map.width"
            :height="map.height"
            :halls="map.halls"
            :artifacts="map.artifacts"
            :estimate="placedPose"
            :active-id="activeId"
          />

          <a-collapse ghost class="rehearsal">
            <a-collapse-panel key="lab" header="没有摄像头时的算法演练">
              <p class="hint">这里用采样地图回放光照和人流策略，不是眼镜的正常用法。</p>
              <div class="move">
                <a-button @click="nudge(0.35, 0)">向前</a-button>
                <a-button @click="turn(-0.18)">左转</a-button>
                <a-button @click="turn(0.18)">右转</a-button>
                <a-button @click="faceNearest">面向最近文物</a-button>
              </div>
              <div class="readout">x {{ pose.x.toFixed(1) }} · y {{ pose.y.toFixed(1) }} · {{ yawDeg }}°</div>
              <a-segmented v-model:value="lighting" block :options="lightOptions" />
              <div class="field">人流 {{ Math.round(personRatio * 100) }}%</div>
              <a-slider v-model:value="personRatio" :min="0" :max="0.9" :step="0.05" />
              <a-button block :loading="locating" @click="rehearse">按这个位姿演练</a-button>
              <a-button block @click="runCheck">跑定位自检</a-button>
            </a-collapse-panel>
          </a-collapse>
        </aside>

        <section class="stage">
          <CameraStage ref="camera" :ready="cameraOn" :still="still" :mark="mark" :chip="chip" :caption="guideText" @pick="measurePoint" />
        </section>

        <aside class="side">
          <ResultPanel :result="result" />
        </aside>
      </main>

      <a-modal v-model:open="checkOpen" title="定位自检" :footer="null" width="860px">
        <a-table :data-source="checks" :columns="columns" :pagination="false" row-key="name" size="small" />
      </a-modal>
    </div>
  </a-config-provider>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { message, theme } from 'ant-design-vue'
import zhCN from 'ant-design-vue/es/locale/zh_CN'
import CameraStage from './components/CameraStage.vue'
import FloorPlan from './components/FloorPlan.vue'
import ResultPanel from './components/ResultPanel.vue'
import { api } from './api'

const themeConfig = {
  algorithm: theme.darkAlgorithm,
  token: { colorPrimary: '#d4b483', colorBgBase: '#14120f', borderRadius: 8 }
}
const LIGHTS = {
  normal: { label: '正常展陈', brightness: 0.58, colorCast: 0.06 },
  dim: { label: '局部关灯', brightness: 0.16, colorCast: 0.48 },
  spot: { label: '射灯加强', brightness: 0.86, colorCast: 0.42 },
  day: { label: '自然光混入', brightness: 0.72, colorCast: 0.55 }
}

const emptyMap = { width: 28, height: 21, halls: [], artifacts: [] }
const map = ref(emptyMap)
const online = ref(false)
const camera = ref(null)
const cameraOn = ref(false)
const autoLook = ref(false)
const looking = ref(false)
const locating = ref(false)
const result = ref(null)
const question = ref('我现在看着什么')
const guideText = ref('')
const guideSource = ref('')
const checkOpen = ref(false)
const checks = ref([])
const registered = ref([])
const registeredName = ref('')
const locatingRegistered = ref(false)
const uploading = ref(false)
const fileInput = ref(null)
const still = ref('')
const referenceImage = ref('')
const mark = ref(null)
const registeredOptions = computed(() => registered.value.map((item) => ({
  value: item.name,
  label: `${item.label} · y ${item.y}`
})))
const pose = reactive({ x: 6.2, y: 4.5, yaw: 0 })
const lighting = ref('normal')
const personRatio = ref(0)
const glare = ref(0.08)
const blur = ref(0)

const lightOptions = Object.entries(LIGHTS).map(([value, item]) => ({ label: item.label, value }))
const light = computed(() => LIGHTS[lighting.value])
const yawDeg = computed(() => Math.round(pose.yaw * 180 / Math.PI))
const placedPose = computed(() => {
  if (!result.value || !result.value.pose || result.value.hallId === 'server-trial') return null
  return result.value.pose
})
const activeId = computed(() => result.value && result.value.artifact ? result.value.artifact.id : '')
const sourceLabel = computed(() => {
  if (guideSource.value === 'agent') return '模型在看画面'
  if (guideSource.value === 'no-vision') return '模型不能看图'
  if (guideSource.value === 'rehearsal') return '算法演练'
  if (guideSource.value === 'colmap') return '重建坐标'
  if (guideSource.value === 'upload') return '上传照片'
  return guideSource.value
})
const chip = computed(() => {
  if (!cameraOn.value) return '摄像头未打开'
  if (looking.value) return '正在看这一帧'
  if (!result.value) return '镜头就绪'
  const coordinates = result.value.coordinates
  if (coordinates && coordinates.known && result.value.hallName) {
    return `${result.value.hallName}  x ${coordinates.x}  y ${coordinates.y}  ${coordinates.yawDeg}°`
  }
  return '不在已建图的展厅，没有坐标'
})
const mapHint = computed(() => {
  if (result.value?.hallId === 'server-trial' && result.value.coordinates?.known) {
    return '坐标来自 COLMAP 重建，不是这块演示平面图上的位置，所以图上不标点。'
  }
  if (placedPose.value && result.value?.hallName) return `几何定位落在${result.value.hallName}`
  return '摄像头这帧还对不上已建好的展厅地图，所以图上不标一个假位置。'
})

const columns = [
  { title: '场景', dataIndex: 'name' },
  { title: '状态', dataIndex: 'status', width: 110 },
  { title: '文物', dataIndex: 'artifactName', width: 180 },
  { title: '位置误差 m', dataIndex: 'positionError', width: 110 },
  { title: '通过', dataIndex: 'pass', width: 70, customRender: ({ text }) => text ? '是' : '否' }
]

function pickUpload() {
  fileInput.value?.click()
}

async function measurePoint(point) {
  if (!referenceImage.value) {
    message.warning('先上传一张已经配准的展厅照片，再在画面上点位置')
    return
  }
  try {
    const { data } = await api.post('/localize/measure', null, {
      params: { name: referenceImage.value, x: point.pixelX, y: point.pixelY }
    })
    mark.value = { left: point.localX, top: point.localY, text: data.text }
  } catch (error) {
    message.error(error.response?.data?.message || '这个位置量不出来')
  }
}

async function uploadFrame(event) {
  const file = event.target.files && event.target.files[0]
  event.target.value = ''
  if (!file) return
  uploading.value = true
  if (still.value) URL.revokeObjectURL(still.value)
  still.value = URL.createObjectURL(file)
  closeCamera()
  try {
    const form = new FormData()
    form.append('file', file, file.name)
    const { data } = await api.post('/localize/frame', form)
    result.value = data
    guideText.value = data.advice || ''
    guideSource.value = 'upload'
    referenceImage.value = data.referenceImage || ''
    mark.value = null
  } catch (error) {
    message.error(error.response?.data?.message || error.message || '这张照片没定位成功')
  } finally {
    uploading.value = false
  }
}

async function openCamera() {
  try {
    if (still.value) {
      URL.revokeObjectURL(still.value)
      still.value = ''
    }
    await camera.value.start()
    cameraOn.value = true
  } catch (error) {
    cameraOn.value = false
    message.error('没有拿到摄像头。请在浏览器里允许使用相机。')
  }
}

function closeCamera() {
  autoLook.value = false
  camera.value?.stop()
  cameraOn.value = false
}

async function lookOnce() {
  if (!cameraOn.value || looking.value) return
  looking.value = true
  try {
    const blob = await camera.value.capture()
    const form = new FormData()
    form.append('file', blob, 'frame.jpg')
    form.append('question', question.value || '我现在看着什么')
    const { data } = await api.post('/glasses/look', form)
    result.value = data.localization
    guideText.value = data.guide?.text || ''
    guideSource.value = data.guide?.source || ''
  } catch (error) {
    message.error(error.response?.data?.message || error.message || '这一帧没看成')
  } finally {
    looking.value = false
  }
}

function play() {
  if (!guideText.value || !window.speechSynthesis) return
  window.speechSynthesis.cancel()
  const utterance = new SpeechSynthesisUtterance(guideText.value)
  utterance.lang = 'zh-CN'
  window.speechSynthesis.speak(utterance)
}

function inside(x, y) {
  return map.value.halls.some((hall) => x >= hall.x0 && x <= hall.x1 && y >= hall.y0 && y <= hall.y1)
}

function nudge(forward, side) {
  const nx = pose.x + Math.cos(pose.yaw) * forward - Math.sin(pose.yaw) * side
  const ny = pose.y + Math.sin(pose.yaw) * forward + Math.cos(pose.yaw) * side
  if (!inside(nx, ny)) return
  pose.x = Math.round(nx * 100) / 100
  pose.y = Math.round(ny * 100) / 100
}

function turn(delta) {
  pose.yaw = Math.atan2(Math.sin(pose.yaw + delta), Math.cos(pose.yaw + delta))
}

function faceNearest() {
  let best = null
  let bestDist = Infinity
  for (const item of map.value.artifacts) {
    const dist = Math.hypot(item.x - pose.x, item.y - pose.y)
    if (dist < bestDist) {
      best = item
      bestDist = dist
    }
  }
  if (best) pose.yaw = Math.atan2(best.y - pose.y, best.x - pose.x)
}

async function rehearse() {
  locating.value = true
  try {
    const prev = placedPose.value
    const { data } = await api.post('/localize/simulate', {
      x: pose.x,
      y: pose.y,
      yaw: pose.yaw,
      brightness: light.value.brightness,
      colorCast: light.value.colorCast,
      glare: glare.value,
      blur: blur.value,
      personRatio: personRatio.value,
      prevX: prev ? prev.x : null,
      prevY: prev ? prev.y : null,
      prevYaw: prev ? prev.yaw : null
    })
    result.value = data
    guideText.value = data.advice || ''
    guideSource.value = 'rehearsal'
  } catch (error) {
    message.error(error.response?.data?.message || '演练失败')
  } finally {
    locating.value = false
  }
}

async function locateRegistered() {
  if (!registeredName.value || locatingRegistered.value) return
  locatingRegistered.value = true
  try {
    const { data } = await api.post('/localize/registered', null, { params: { name: registeredName.value } })
    result.value = data
    guideText.value = data.advice || ''
    guideSource.value = 'colmap'
    referenceImage.value = ''
    mark.value = null
  } catch (error) {
    message.error(error.response?.data?.message || '这张照片还没有坐标')
  } finally {
    locatingRegistered.value = false
  }
}

async function runCheck() {
  try {
    const { data } = await api.get('/localize/self-check')
    checks.value = data
    checkOpen.value = true
  } catch (error) {
    message.error(error.response?.data?.message || '自检失败')
  }
}

let timer = 0
watch(autoLook, (on) => {
  clearInterval(timer)
  if (!on) return
  timer = setInterval(() => {
    if (!looking.value) lookOnce()
  }, 6000)
})

onMounted(async () => {
  try {
    const health = await api.get('/health')
    online.value = health.data.status === 'ok'
    const mapRes = await api.get('/museum/map')
    map.value = mapRes.data
    const known = await api.get('/localize/registered')
    registered.value = known.data || []
    if (registered.value.length) registeredName.value = registered.value[Math.floor(registered.value.length / 2)].name
  } catch (error) {
    online.value = false
    message.warning('后端还没起来。先启动 gaussian，端口 8090。')
  }
})

onBeforeUnmount(() => {
  clearInterval(timer)
  camera.value?.stop()
  if (still.value) URL.revokeObjectURL(still.value)
  window.speechSynthesis?.cancel()
})
</script>

<style scoped>
.page { height: 100vh; display: grid; grid-template-rows: 72px 1fr; }
.top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0 22px;
  border-bottom: 1px solid rgba(212, 180, 131, 0.18);
}
.kicker { font-size: 11px; letter-spacing: 0.16em; color: #d4b483; text-transform: uppercase; }
h1 { margin: 0; font-size: 28px; font-weight: 600; }
.status { display: flex; flex-direction: column; align-items: flex-end; gap: 4px; color: rgba(243, 234, 216, 0.7); font-size: 13px; }
main {
  min-height: 0;
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr) 340px;
  gap: 16px;
  padding: 16px;
}
.dock, .side { min-height: 0; overflow: auto; padding: 4px; }
.side { display: flex; flex-direction: column; }
.side :deep(.panel) { flex: 1; min-height: 0; }
.stage { min-width: 0; min-height: 0; }
h2 { margin: 8px 0; font-size: 14px; letter-spacing: 0.08em; color: #e7c27a; font-weight: 600; }
.hint { margin: 0 0 10px; color: rgba(243, 234, 216, 0.62); font-size: 12px; line-height: 1.6; }
.actions, .move { display: flex; flex-direction: column; gap: 8px; }
.actions :deep(.ant-select) { width: 100%; }
.move { display: grid; grid-template-columns: 1fr 1fr; }
.row { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-top: 8px; }
.ask { margin-top: 12px; }
.readout, .field { margin: 8px 0; font-size: 12px; color: rgba(243, 234, 216, 0.75); }
.rehearsal { margin-top: 16px; }
@media (max-width: 1100px) {
  .page { height: auto; }
  main { grid-template-columns: 1fr; }
  .stage { min-height: 520px; }
}
</style>
