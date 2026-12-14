<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from "vue";

const SERVER = "http://10.100.77.104:8765";
const secure = window.isSecureContext;
const videoRef = ref(null);
const hint = ref(
  secure
    ? "点下面按钮，用后置摄像头一直定位。"
    : "请用 https 打开这个页面，例如 https://192.168.106.125:5174 。浏览器才允许网页直接开摄像头。",
);
const statusText = ref("正在连接地图");
const statusKind = ref("");
const note = ref(`正在连接 ${SERVER}`);
const x = ref(null);
const y = ref(null);
const z = ref(null);
const elapsed = ref(null);
const mapReady = ref(false);
const phase = ref("idle");
const busy = ref(false);
let stream = null;
let looping = false;

const buttonText = computed(() => {
  if (!secure) return "需要 https 才能开摄像头";
  if (phase.value === "live") return "暂停";
  if (phase.value === "paused") return "继续实时定位";
  return "开始实时定位";
});
const buttonDisabled = computed(() => !secure);

function textOf(value) {
  return value == null ? "—" : Number(value).toFixed(3);
}

function timeOf(value) {
  return value == null ? "—" : Number(value).toFixed(1);
}

async function refresh() {
  try {
    const data = await (await fetch("/api/status")).json();
    mapReady.value = !!data.ready;
    statusText.value = data.ready ? "地图已就绪" : "地图未就绪";
    statusKind.value = data.ready ? "ok" : "bad";
    const mapLine = data.ready
      ? `${data.message} 已配准 ${data.registered} 张，三维点 ${data.points} 个。`
      : data.message;
    note.value = `${mapLine} 服务 ${SERVER}。坐标不是米，内点要达到 30。`;
  } catch {
    mapReady.value = false;
    statusKind.value = "bad";
    statusText.value = "连不上服务器";
    note.value = `连不上 ${SERVER}。确认服务器上的黑窗口还开着。`;
  }
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function openCamera() {
  stream = await navigator.mediaDevices.getUserMedia({
    audio: false,
    video: { facingMode: { ideal: "environment" } },
  });
  videoRef.value.srcObject = stream;
  videoRef.value.muted = true;
  await videoRef.value.play();
  hint.value = "";
}

function currentFrame() {
  const video = videoRef.value;
  let width = video?.videoWidth || 0;
  let height = video?.videoHeight || 0;
  if (!width || !height) return Promise.resolve(null);
  const scale = Math.min(1, 1600 / Math.max(width, height));
  width = Math.round(width * scale);
  height = Math.round(height * scale);
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;
  canvas.getContext("2d").drawImage(video, 0, 0, width, height);
  return new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", 0.85));
}

async function trackLoop() {
  looping = true;
  while (stream) {
    if (phase.value !== "live") {
      await sleep(300);
      continue;
    }
    if (!mapReady.value) {
      await sleep(1000);
      continue;
    }
    const blob = await currentFrame();
    if (blob && phase.value === "live") await localize(blob);
  }
  looping = false;
}

async function localize(blob) {
  if (!blob || busy.value) return;
  busy.value = true;
  statusText.value = "正在对照地图";
  statusKind.value = "";
  const started = performance.now();
  try {
    const response = await fetch("/api/localize", {
      method: "POST",
      headers: { "Content-Type": "image/jpeg" },
      body: blob,
    });
    const data = await response.json();
    elapsed.value = (performance.now() - started) / 1000;
    x.value = data.x;
    y.value = data.y;
    z.value = data.z;
    const extra = data.inliers == null ? "" : ` 内点 ${data.inliers}`;
    const timeText = ` 耗时 ${elapsed.value.toFixed(1)} 秒`;
    statusText.value = (data.ok ? "定位成功" : "未定位") + extra + timeText;
    statusKind.value = data.ok ? "ok" : "bad";
    note.value = `${data.message || ""} 摄像头保持开着，这一帧算完会自动用当前画面再算。`;
  } catch {
    elapsed.value = (performance.now() - started) / 1000;
    statusKind.value = "bad";
    statusText.value = `定位失败 耗时 ${elapsed.value.toFixed(1)} 秒`;
    note.value = "这一帧没送到服务器。摄像头还开着，会再试。";
  }
  busy.value = false;
}

async function onButton() {
  if (!secure) return;
  if (phase.value === "live") {
    phase.value = "paused";
    return;
  }
  if (!stream) {
    try {
      await openCamera();
    } catch {
      hint.value = "摄像头没打开。请允许使用摄像头后再点一次。";
      return;
    }
  }
  phase.value = "live";
  if (!looping) trackLoop();
}

onMounted(() => {
  refresh();
});

onBeforeUnmount(() => {
  stream?.getTracks().forEach((track) => track.stop());
});
</script>

<template>
  <div class="app">
    <div class="stage">
      <video ref="videoRef" autoplay muted playsinline></video>
      <div class="veil"></div>
      <div class="reticle"></div>
      <p v-if="hint" class="hint">{{ hint }}</p>
      <header>
        <div class="brand">休息区</div>
        <div class="state" :class="statusKind">{{ statusText }}</div>
      </header>
    </div>
    <footer>
      <div class="nums">
        <div><span>X</span><b>{{ textOf(x) }}</b></div>
        <div><span>Y</span><b>{{ textOf(y) }}</b></div>
        <div><span>Z</span><b>{{ textOf(z) }}</b></div>
        <div><span>耗时 · 秒</span><b>{{ timeOf(elapsed) }}</b></div>
      </div>
      <button type="button" :disabled="buttonDisabled" @click="onButton">{{ buttonText }}</button>
      <p class="note">{{ note }}</p>
    </footer>
  </div>
</template>

<style>
:root { color-scheme: dark; }
* { box-sizing: border-box; }
html, body, #app { margin: 0; height: 100%; background: #07080a; color: #f4f1ea; font-family: "Segoe UI", "PingFang SC", sans-serif; }
body { min-height: 100dvh; }
.app { width: min(100%, 440px); min-height: 100dvh; margin: 0 auto; display: flex; flex-direction: column; }
.stage { position: relative; flex: 1; min-height: 320px; background: #101216; overflow: hidden; }
.stage video { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; background: #101216; }
.veil { position: absolute; inset: 0; background: linear-gradient(180deg, rgba(0,0,0,.45), transparent 28%, transparent 58%, rgba(0,0,0,.72)); pointer-events: none; }
.reticle { position: absolute; left: 50%; top: 46%; width: 84px; height: 84px; transform: translate(-50%, -50%); border: 1px solid rgba(255,255,255,.85); border-radius: 50%; pointer-events: none; }
.reticle:before, .reticle:after { content: ""; position: absolute; background: rgba(255,255,255,.85); }
.reticle:before { left: 50%; top: -10px; bottom: -10px; width: 1px; }
.reticle:after { top: 50%; left: -10px; right: -10px; height: 1px; }
.hint { position: absolute; left: 24px; right: 24px; top: 22%; margin: 0; text-align: center; font-size: 16px; line-height: 1.6; color: rgba(244,241,234,.86); }
header, footer { position: relative; z-index: 2; padding: 16px 18px calc(16px + env(safe-area-inset-bottom)); }
header { position: absolute; top: 0; left: 0; right: 0; padding-top: calc(14px + env(safe-area-inset-top)); display: flex; justify-content: space-between; align-items: baseline; }
.brand { font-size: 13px; letter-spacing: .18em; }
.state { font-size: 13px; color: #d7b56d; }
.state.ok { color: #9ddeaf; }
.state.bad { color: #e7a097; }
footer { background: rgba(7,8,10,.92); }
.nums { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; margin-bottom: 12px; }
.nums div { background: #16181d; border-radius: 10px; padding: 10px 12px; }
.nums span { display: block; font-size: 11px; letter-spacing: .12em; color: #9a948a; }
.nums b { display: block; margin-top: 4px; font-size: 18px; font-weight: 560; font-variant-numeric: tabular-nums; }
button { width: 100%; appearance: none; border: 0; border-radius: 999px; padding: 14px 16px; font-size: 16px; background: #f4f1ea; color: #16140f; }
button:disabled { opacity: .45; }
.note { margin: 10px 2px 0; font-size: 12px; line-height: 1.5; color: #9a948a; }
</style>
