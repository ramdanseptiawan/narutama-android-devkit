// Run after prepare.sh with Chrome, playwright-core and a trusted single APK.
const { chromium } = require('playwright-core');
const path = require('node:path');
const assert = require('node:assert/strict');

async function smoke(apk) {
    assert(apk, 'Pass a test APK as the first argument');
    const browser = await chromium.launch({ channel: 'chrome', headless: true });
    try {
        const page = await browser.newPage({ viewport: { width: 390, height: 800 } });
        const origin = 'https://preview.narutama.invalid';
        const assets = path.resolve(__dirname, '../../build/emudroidlite-assets/emudroidlite');
        const ui = path.join(__dirname, 'assets/emudroidlite');
        await page.route('**/*', route => {
            const url = new URL(route.request().url());
            const name = url.pathname.slice(1);
            if (url.origin !== origin || !/^[a-z]+\.[a-z]+$/.test(name)) return route.abort();
            if (name === 'preview.apk') return route.fulfill({ path: apk });
            const root = ['index.html', 'preview.js'].includes(name) ? ui : assets;
            return route.fulfill({ path: path.join(root, name) });
        });
        await page.goto(origin + '/index.html');
        const ready = page.getByText('Temporary session', { exact: true });
        await ready.waitFor({ timeout: 60000 });
        await Promise.all([
            page.waitForEvent('load'),
            page.getByRole('button', { name: 'Restart' }).click()
        ]);
        await ready.waitFor({ timeout: 60000 });
        console.log('APK rendered on initial launch and restart.');
    } finally {
        await browser.close();
    }
}
smoke(process.argv[2]).catch(error => {
    console.error(error);
    process.exitCode = 1;
});
