const assert = require('assert/strict');

module.exports = async function supportPage({browser, url, screenshotsDir}) {
  const context = await browser.newContext({viewport: {width: 1280, height: 720}});
  try {
    const page = await context.newPage();
    const imageResponses = [];
    page.on('response', response => {
      if (/\/assets\/support-(wechat|alipay)\.png$/.test(response.url())) imageResponses.push(response);
    });
    await page.goto(url);
    await page.waitForFunction(() => document.getElementById('connection-label').textContent === '预览数据');
    await page.locator('[data-page="support"]').click();
    await page.waitForSelector('.support-page');

    assert.equal(await page.locator('.support-card').count(), 2, 'both donation methods are available');
    assert.deepEqual(await page.locator('.support-amount').allTextContents(), ['¥20.00', '¥20.00'], 'both cards disclose the fixed 20 yuan amount');
    assert.deepEqual(await page.locator('.support-card img').evaluateAll(images => images.map(image => image.alt)), ['微信打赏二维码，固定金额20元', '支付宝打赏二维码，固定金额20元']);
    await page.waitForFunction(() => Array.from(document.querySelectorAll('.support-card img')).every(image => image.complete && image.naturalWidth > 0));
    assert.deepEqual(imageResponses.map(response => response.headers()['content-type']), ['image/png', 'image/png'], 'embedded QR assets are served with an image content type');

    await page.locator('[data-page="support"]').focus();
    await page.keyboard.press('ArrowRight');
    await page.waitForFunction(() => document.activeElement.getAttribute('data-focus') === 'support-wechat');
    await page.keyboard.press('ArrowRight');
    await page.waitForFunction(() => document.activeElement.getAttribute('data-focus') === 'support-alipay');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => !document.getElementById('modal-root').hidden && document.activeElement.id === 'support-close');
    assert.match(await page.locator('#support-modal-title').textContent(), /支付宝打赏.*¥20\.00/);
    await page.waitForFunction(() => { const image = document.getElementById('support-large-qr'); return image && image.complete && image.naturalWidth > 0; });
    assert.equal(await page.locator('#support-large-qr').evaluate(image => image.naturalWidth), await page.locator('.support-card[data-method="alipay"] img').evaluate(image => image.naturalWidth), 'enlarged modal shows the selected QR');
    await page.keyboard.press('ArrowDown');
    assert.equal(await page.evaluate(() => document.activeElement.id), 'support-close', 'the enlarged QR modal keeps focus on its close action');
    await page.keyboard.press('Escape');
    await page.waitForFunction(() => document.getElementById('modal-root').hidden && document.activeElement.getAttribute('data-focus') === 'support-alipay');

    if (screenshotsDir) await page.screenshot({path: require('path').join(screenshotsDir, 'support-page-1280.png')});
    await page.setViewportSize({width: 960, height: 540});
    await page.evaluate(() => document.documentElement.classList.add('legacy-layout'));
    const layout = await page.evaluate(() => {
      const cards = Array.from(document.querySelectorAll('.support-card')).map(card => card.getBoundingClientRect());
      return {separate: cards[1].left >= cards[0].right, visible: cards.every(card => card.width > 0 && card.height > 0)};
    });
    assert.equal(layout.visible, true, 'support cards remain visible in the legacy viewport');
    assert.equal(layout.separate, true, 'legacy support cards keep a clear horizontal gap');
    if (screenshotsDir) await page.screenshot({path: require('path').join(screenshotsDir, 'support-page-legacy-960.png')});
  } finally {
    await context.close();
  }
  console.log('Support page: fixed-amount QRs, D-pad entry, enlarged modal, Back focus restore and legacy layout passed');
};
