'use strict';
const $ = (id) => document.getElementById(id);
const canvas = $('screen');
const picture = canvas.getContext('2d', { alpha: false });
const typing = $('typing');

// -- connection -------------------------------------------------------------------
const REFUSED = 4403, REPLACED = 4409, BUSY = 4423; // the same codes as in LaptopLink.java
const RETRY_MS = 1500;
let socket = null;
let stopped = false; // the laptop asked to end it

function connect() {
  const ws = new WebSocket(`ws://${location.host}/live`);
  ws.binaryType = 'arraybuffer';
  socket = ws;
  ws.onmessage = ({ data }) => (typeof data === 'string' ? onState(JSON.parse(data)) : onPicture(ws, data));
  ws.onclose = ({ code }) => {
    if (socket !== ws) return;
    socket = null;
    if (code === REFUSED) return cover('Phone par "Nahi" dabaya gaya', 'Agar ye laptop aap ka hai to dobara koshish karein.', 'Dobara koshish karein');
    if (code === REPLACED) return cover('Phone kisi doosri window mein khula hai', 'Aik waqt mein aik hi jagah chalta hai.', 'Yahan kholein');
    if (stopped) { stopped = false; cover('Screen share band ho gaya', 'Dobara dekhna ho to phone par app khol kar "Shuru karein" dabayein. Ye khud jur jayega.'); }
    else if (code === BUSY) cover('Phone par aik sawal khula hua hai', 'Pehle us ka jawab dein, phir ye khud jur jayega.');
    else cover('Phone se rabta nahi hai', 'Phone par Phone Screen app kholein aur "Shuru karein" dabayein. Dono aik hi Wi-Fi par hon. Ye khud dobara jur jayega.');
    setTimeout(connect, RETRY_MS);
  };
}

function send(message) {
  if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(message));
}

function onState(state) {
  if (state.t === 'ask') {
    cover('Phone par dekhein', 'Agar phone par bhi yehi number hai to wahan "Haan, jorein" dabayein. Ye sirf pehli dafa hota hai.', '', state.number);
  } else if (state.t === 'ok') {
    $('cover').hidden = true;
    $('view-only').hidden = state.control || !state.possible;
    $('app').classList.toggle('watch', !state.possible);
    typing.focus();
  }
}

function cover(headline, detail, button = '', number = '') {
  $('headline').textContent = headline;
  $('detail').textContent = detail;
  $('again').textContent = button;
  $('again').hidden = !button;
  $('number').textContent = number;
  $('number').hidden = !number;
  $('cover').hidden = false;
}

$('again').addEventListener('click', () => {
  cover('Phone se jur raha hai…', '');
  connect();
});

// -- picture ------------------------------------------------------------------------
async function onPicture(ws, data) {
  const header = new DataView(data, 0, 8);
  const width = header.getUint16(0), height = header.getUint16(2), n = header.getUint32(4);
  try {
    const bitmap = await createImageBitmap(new Blob([new Uint8Array(data, 8)], { type: 'image/jpeg' }));
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width;
      canvas.height = height;
      fit();
    }
    picture.drawImage(bitmap, 0, 0);
    bitmap.close();
  } finally {
    if (ws === socket) send({ t: 'drawn', n });
  }
}

/** As large as possible without cutting anything off. */
function fit() {
  const room = $('stage').getBoundingClientRect();
  const scale = Math.min((room.width - 24) / canvas.width, (room.height - 24) / canvas.height);
  canvas.style.width = `${canvas.width * scale}px`;
  canvas.style.height = `${canvas.height * scale}px`;
}
new ResizeObserver(fit).observe($('stage'));

// -- mouse ----------------------------------------------------------------------------
let pressed = false;

function touch(action, event) {
  const box = canvas.getBoundingClientRect();
  send({ t: 'touch', a: action, x: (event.clientX - box.left) / box.width, y: (event.clientY - box.top) / box.height });
}

canvas.addEventListener('pointerdown', (event) => {
  event.preventDefault(); // keeps the focus in the text field
  typing.focus();
  if (event.button !== 0 || pressed) return;
  endScroll();
  pressed = true;
  canvas.setPointerCapture(event.pointerId);
  touch('down', event);
});
canvas.addEventListener('pointermove', (event) => {
  if (pressed) touch('move', event);
});
for (const type of ['pointerup', 'pointercancel']) {
  canvas.addEventListener(type, (event) => {
    if (!pressed || (type === 'pointerup' && event.button !== 0)) return;
    pressed = false;
    touch('up', event);
  });
}
canvas.addEventListener('contextmenu', (event) => {
  event.preventDefault();
  if (!pressed) send({ t: 'press', k: 'back' });
});

// The wheel moves an invisible finger, a little in every frame, and lifts it once it rests.
// Lifting it at rest keeps the list from flying on.
const EDGE = 0.04, REST_FRAMES = 8;
let scroll = null;

canvas.addEventListener('wheel', (event) => {
  event.preventDefault();
  if (pressed || event.ctrlKey) return;
  const box = canvas.getBoundingClientRect();
  const lines = event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 33 : 1;
  if (!scroll) {
    const x = (event.clientX - box.left) / box.width, y = (event.clientY - box.top) / box.height;
    scroll = { x, y, startX: x, startY: y, left: 0, up: 0, rest: 0 };
    send({ t: 'touch', a: 'down', x, y });
    requestAnimationFrame(moveScroll);
  }
  scroll.left += (event.deltaX * lines) / box.width;
  scroll.up += (event.deltaY * lines) / box.height;
}, { passive: false });

function moveScroll() {
  if (!scroll) return;
  const stepX = scroll.left * 0.3, stepY = scroll.up * 0.3;
  scroll.left -= stepX;
  scroll.up -= stepY;
  const x = scroll.x - stepX, y = scroll.y - stepY;
  if (x < EDGE || x > 1 - EDGE || y < EDGE || y > 1 - EDGE) {
    // At the edge of the screen: lift the finger and go on from where it started.
    send({ t: 'touch', a: 'up', x: scroll.x, y: scroll.y });
    scroll.x = Math.min(1 - EDGE, Math.max(EDGE, scroll.startX));
    scroll.y = Math.min(1 - EDGE, Math.max(EDGE, scroll.startY));
    send({ t: 'touch', a: 'down', x: scroll.x, y: scroll.y });
  } else {
    scroll.x = x;
    scroll.y = y;
    send({ t: 'touch', a: 'move', x, y });
  }
  scroll.rest = Math.abs(stepX) + Math.abs(stepY) < 0.0005 ? scroll.rest + 1 : 0;
  if (scroll.rest > REST_FRAMES) endScroll();
  else requestAnimationFrame(moveScroll);
}

function endScroll() {
  if (scroll) send({ t: 'touch', a: 'up', x: scroll.x, y: scroll.y });
  scroll = null;
}

// -- keyboard ---------------------------------------------------------------------------
const KEYS = {
  Enter: 'enter', Backspace: 'backspace', Delete: 'delete', Tab: 'tab', Escape: 'back',
  ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down',
};

typing.addEventListener('keydown', (event) => {
  if (event.isComposing || event.ctrlKey || event.altKey || event.metaKey || !KEYS[event.key]) return;
  event.preventDefault();
  send({ t: 'press', k: KEYS[event.key] });
});
typing.addEventListener('input', (event) => {
  if (!event.isComposing) sendTyped();
});
typing.addEventListener('compositionend', sendTyped);

function sendTyped() {
  if (typing.value) send({ t: 'type', s: typing.value });
  typing.value = '';
}

// -- buttons ------------------------------------------------------------------------------
document.querySelector('nav').addEventListener('click', (event) => {
  const button = event.target.closest('[data-press]');
  if (button) send({ t: 'press', k: button.dataset.press });
  typing.focus();
});
$('stop').addEventListener('click', () => {
  if (!confirm('Screen share band karein?')) return;
  stopped = true;
  send({ t: 'stop' });
});
$('full').addEventListener('click', () => {
  if (document.fullscreenElement) document.exitFullscreen();
  else document.documentElement.requestFullscreen();
});
$('help-open').addEventListener('click', () => $('help').showModal());
$('help').addEventListener('close', () => typing.focus());
addEventListener('focus', () => typing.focus());

connect();
