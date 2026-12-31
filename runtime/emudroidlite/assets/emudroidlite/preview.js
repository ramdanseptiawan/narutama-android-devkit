'use strict';
const canvas = document.querySelector('canvas');
const input = document.querySelector('input');
const statusLine = document.querySelector('output');
const show = text => { statusLine.textContent = text; };
const worker = new Worker('device.js');
const send = message => worker.postMessage(message);
const key = code => {
    send({t:'key', a:0, code});
    send({t:'key', a:1, code});
};
document.querySelector('#restart').onclick = () => location.reload();
document.querySelector('#back').onclick = () => key(4);
document.querySelector('#keyboard').onclick = () => input.focus();
input.oninput = () => {
    if (input.value) send({t:'text', s:input.value});
    input.value = '';
};
input.onkeydown = e => {
    if (e.key === 'Backspace') key(67);
    if (e.key === 'Enter') key(66);
};
let width = canvas.width, height = canvas.height;
for (const [a, type] of ['pointerdown','pointerup','pointermove','pointercancel'].entries()) {
    canvas.addEventListener(type, e => {
        if (!e.isPrimary) return;
        if (a === 0) canvas.setPointerCapture(e.pointerId);
        if (!canvas.hasPointerCapture(e.pointerId)) return;
        const rect = canvas.getBoundingClientRect();
        send({t:'touch', a, x:(e.clientX-rect.left)*width/rect.width, y:(e.clientY-rect.top)*height/rect.height});
    });
}
async function local(path) {
    const response = await fetch(path, {cache:'no-store'});
    if (!response.ok) throw new Error('Cannot load ' + path);
    return response;
}
async function start() {
    if (!canvas.transferControlToOffscreen || !navigator.locks || !window.WebAssembly)
        throw new Error('Update Android System WebView to run previews.');
    const packs = await (await local('packs.json')).json();
    const surface = canvas.transferControlToOffscreen();
    worker.postMessage({t:'init', canvas:surface, dpi:320, wasm:'emudroid.wasm',
        packs:packs.packs.map(p => ({url:p.file, size:p.size})), apps:{}, forget:true}, [surface]);
}
let stage = 'boot';
worker.onerror = e => show(e.message || 'WebView worker failed');
worker.onmessage = async ({data:d}) => {
    if (d.load) show('Loading Android ' + Math.round(100*d.load/d.of) + '%');
    if (d.taken) show('Close the other EmuDroid Lite session.');
    if (d.turned) {
        [width,height] = d.turned;
        canvas.classList.toggle('wide', width > height);
    }
    if (d.booted) return show('Boot failed (' + d.booted + ')');
    if (d.booted === 0 && stage === 'boot') {
        stage = 'adding';
        show('Loading APK…');
        try {
            const apk = await (await local('preview.apk')).blob();
            send({t:'add', file:new File([apk], 'preview.apk')});
        } catch (e) { show(e.message); }
    } else if (d.added) {
        stage = 'added';
    } else if (d.booted === 0 && stage === 'added') {
        stage = 'running';
        show('Opening app…');
        send({t:'open', what:'/data/app/preview.apk'});
    }
    if (d.event?.startsWith('drawn ') && stage === 'running') show('Temporary session');
    if (d.event === 'keyboard 1') input.focus();
    if (d.event === 'keyboard 0') input.blur();
    if (/^(dead|crash) /.test(d.event)) show(d.event.slice(0,180));
};
start().catch(e => show(e.message));
