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
    assert.equal(await page.locator('.support-amount').count(), 0, 'the fixed amount is not repeated outside the QR images');
    assert.doesNotMatch(await page.locator('.support-page').innerText(), /¥20\.00|固定金额/, 'the page does not repeat the amount shown in the QR images');
    assert.deepEqual(await page.locator('.support-card img').evaluateAll(images => images.map(image => image.alt)), ['微信打赏二维码', '支付宝打赏二维码']);
    assert.deepEqual(await page.locator('.support-card-hint').allTextContents(), ['微信扫一扫', '支付宝扫一扫']);
    await page.waitForFunction(() => Array.from(document.querySelectorAll('.support-card img')).every(image => image.complete && image.naturalWidth > 0));
    const imageEdges = await page.locator('.support-card img').evaluateAll(images => images.map(image => {
      const canvas = document.createElement('canvas');
      canvas.width = image.naturalWidth;
      canvas.height = image.naturalHeight;
      const context = canvas.getContext('2d');
      context.drawImage(image, 0, 0);
      const edges = [];
      edges.push(...context.getImageData(0, 0, canvas.width, 1).data);
      edges.push(...context.getImageData(0, canvas.height - 1, canvas.width, 1).data);
      edges.push(...context.getImageData(0, 0, 1, canvas.height).data);
      edges.push(...context.getImageData(canvas.width - 1, 0, 1, canvas.height).data);
      return edges;
    }));
    assert.equal(imageEdges.every(edge => edge.every((channel, index) => index % 4 === 3 || channel >= 245)), true, 'QR images do not retain colored frame pixels at their edges');
    assert.deepEqual(imageResponses.map(response => response.headers()['content-type']), ['image/png', 'image/png'], 'embedded QR assets are served with an image content type');

    await page.locator('[data-page="support"]').focus();
    await page.keyboard.press('ArrowRight');
    await page.waitForFunction(() => document.activeElement.getAttribute('data-focus') === 'support-wechat');
    await page.keyboard.press('ArrowRight');
    await page.waitForFunction(() => document.activeElement.getAttribute('data-focus') === 'support-alipay');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => !document.getElementById('modal-root').hidden && document.activeElement.id === 'support-close');
    assert.equal(await page.locator('#support-modal-title').textContent(), '支付宝打赏二维码');
    assert.doesNotMatch(await page.locator('.support-modal-dialog').innerText(), /¥20\.00|固定金额/, 'the enlarged dialog does not repeat the amount');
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
