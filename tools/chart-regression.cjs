// Real vendored KLineChart + production host, with an offline, controllable native bridge.
// Requires Playwright; see docs/BUILDING.md. No exchange or application data is contacted.
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');

const assets = path.resolve(__dirname, '../app/src/main/assets/chart');
const html = readFileSync(path.join(assets, 'index.html'), 'utf8').replace(/<script src="[^"]+"><\/script>/g, '');
const chartUrl = 'https://chart.fixture/index.html';
const A = { exchange: 'gate', ticker: 'SPCX/USDT', instId: 'SPCX_USDT', pricePrecision: 2, volumePrecision: 2 };
const B = { exchange: 'binance', ticker: 'BTC/USDT', instId: 'BTCUSDT', pricePrecision: 2, volumePrecision: 2 };
const HOUR = { span: 1, unit: 'hour' };
const DAY = { span: 1, unit: 'day' };
const indexSymbol = name => {
  const pct = name.endsWith('.D');
  return { exchange: 'indices', ticker: name + (pct ? '/PCT' : '/USD'), instId: name,
    pricePrecision: pct ? 3 : 2, volumePrecision: 2, displayLabel: name + (pct ? ' (%)' : ' (USD bn)') };
};
const INDEX = indexSymbol('TOTAL3');
const indexSamples = (unit, count, value = 643) => Array.from({length:count}, (_, i) => {
  const timestamp = unit === 'month' ? Date.UTC(2026, i, 1)
    : Date.UTC(2026, 0, 5 + i * (unit === 'week' ? 7 : 1));
  const close = value * (1 + 0.1 * Math.sin(i / 4));
  return unit === 'day' ? {timestamp, close} :
    {timestamp, close, open: close * 0.99, high: close * 1.03, low: close * 0.96, samples: unit === 'week' ? '7/7' : '20/30'};
});
const studies = Object.entries({
  MA: [5,10,30,60], EMA: [6,12,20], BOLL: [20,2], SAR: [2,2,20], VOL: [5,10,20],
  MACD: [12,26,9], RSI: [6,12,24], KDJ: [9,3,3], CCI: [20], DMI: [14,6], OBV: [30],
}).map(([name, calcParams]) => ({ name, calcParams, pane: ['MA','EMA','BOLL','SAR'].includes(name) ? 'main' : 'sub' }));
const bars = (price) => [0, 1, 2].map(i => ({
  timestamp: 1791273600000 + i * 3600000,
  open: price, high: price + 1, low: price - 1, close: price, volume: 100,
}));
const bandBars = (low, high, open, close) => [0, 1, 2].map(i => ({
  timestamp: 1791273600000 + i * 3600000,
  open, high, low, close, volume: 100,
}));
const variedBars = (closes) => closes.map((close, i) => ({
  timestamp: 1791273600000 + i * 3600000,
  open: close, high: close * 1.1, low: close * 0.9, close, volume: 100,
}));
const tightHighBars = (closes) => closes.map((close, i) => ({
  timestamp: 1791273600000 + i * 3600000,
  open: close, high: close + 0.01, low: close - 0.01, close, volume: 100,
}));

async function paint(page) {
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

async function loadBars(f, symbol, series) {
  const request = await f.swap(symbol);
  await f.reply(request, { bars: series, hasMoreOlder: false });
  await f.page.waitForFunction(() => testChart && testChart.getDataList().length > 0);
  await paint(f.page);
  assert.equal((await f.data()).length, series.length);
}

function near(actual, expected, tolerance, message) {
  assert.ok(Number.isFinite(actual), `${message}: expected a finite value, got ${actual}`);
  assert.ok(Math.abs(actual - expected) <= tolerance,
    `${message}: expected ${expected} ± ${tolerance}, got ${actual}`);
}

function expectLinearMapping(snapshot, label) {
  const { from, to } = snapshot.range;
  assert.ok(Number.isFinite(from) && Number.isFinite(to) && to > from,
    `${label}: y-axis range must be finite and increasing`);
  const middle = (from + to) / 2;
  near(snapshot.pixels[1], (snapshot.pixels[0] + snapshot.pixels[2]) / 2, 2,
    `${label}: midpoint must map linearly`);
  near(snapshot.middleValue, middle, Math.max(Math.abs(middle) * 0.01, 0.01),
    `${label}: pixel-to-value conversion must use the same linear scale`);
}

async function fixture(browser, fragment = '') {
  const context = await browser.newContext({ viewport: { width: 400, height: 700 }, hasTouch: true });
  await context.route('**/*', route => route.abort());
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  // Use the real page for first paint, then load the scripts around the test bridge below.
  await page.route(chartUrl, route => route.fulfill({ contentType: 'text/html', body: html }));
  await page.goto(chartUrl + fragment);
  await page.evaluate(() => {
    window.requests = [];
    window.Native = {
      postMessage(raw) {
        const message = JSON.parse(raw);
        requests.push(message);
        if (message.id && !['getBars', 'getArchive'].includes(message.action)) {
          queueMicrotask(() => Native.onmessage({ data: JSON.stringify({ id: message.id, result: {} }) }));
        }
      },
    };
  });
  await page.addScriptTag({ path: path.join(assets, 'vendor/klinecharts.js') });
  await page.evaluate(() => {
    const init = klinecharts.init;
    klinecharts.init = (...args) => (window.testChart = init(...args));
  });
  await page.addScriptTag({ path: path.join(assets, 'overlays.js') });
  await page.addScriptTag({ path: path.join(assets, 'drawing-input.js') });
  await page.addScriptTag({ path: process.env.CHART_HOST_SCRIPT || path.join(assets, 'chart.js') });
  let generation = 0;
  return {
    page,
    async index(symbol, unit, points, drawings = []) {
      const ready = await page.evaluate(({symbol,unit,points,drawings,generation}) => {
        const ok = tg.setMarket(symbol,{span:1,unit},{day:'1D',week:'1W',month:'1M'}[unit],1,generation,points);
        tg.setDrawings({...symbol,drawings});
        return ok;
      }, {symbol,unit,points,drawings,generation:++generation});
      assert.equal(ready,true);
      await paint(page);
      assert.equal((await this.data()).length, points.length);
    },
    async swap(symbol, period = HOUR, extend = false, preview = false) {
      await page.evaluate(({ symbol, period, generation, extend, preview }) => {
        tg.setMarket(symbol, period, period.unit === 'day' ? '1D' : '1H', 1, generation, null, null, extend, preview);
      }, { symbol, period, generation: ++generation, extend, preview });
      return (await this.requests('getBars')).at(-1);
    },
    requests(action) { return page.evaluate(action => requests.filter(r => r.action === action), action); },
    data() { return page.evaluate(() => testChart.getDataList()); },
    async reply(request, result) {
      await page.evaluate(({ id, result }) => Native.onmessage({ data: JSON.stringify({ id, result }) }), { id: request.id, result });
    },
    async fail(request, retryable = true) {
      await page.evaluate(({ id, retryable }) => Native.onmessage({ data: JSON.stringify({
        id, error: 'offline fixture', failureKind: 'TRANSIENT', retryable,
      }) }), { id: request.id, retryable });
    },
    async load(symbol = A, period = HOUR, price = 166.77) {
      const request = await this.swap(symbol, period);
      await this.reply(request, { bars: bars(price), hasMoreOlder: false });
      assert.equal((await this.data()).at(-1).close, price);
    },
    async close() {
      await context.close();
      assert.deepEqual(errors, [], 'no browser script errors');
    },
  };
}

const tests = [
  ['one timeline keeps venue bars live and separates indicators, source and volume', async f => {
    const first = Date.UTC(2026, 2, 1);
    const venue = Array.from({length: 12}, (_,i) => ({
      timestamp: first + i*86400000, open: 100, close: 101, high: 103, low: 99, volume: 5
    }));
    const points = Array.from({length: 65}, (_,i) => ({
      timestamp: first - (65-i)*86400000, close: 80 + i/10
    }));
    const req = await f.swap(A, DAY, true);
    await f.page.evaluate(() => tg.setIndicators([
      {name:'MA',calcParams:[5],pane:'main'}, {name:'VOL',calcParams:[5],pane:'sub'}
    ]));
    await f.reply(req,{bars:venue,hasMoreOlder:false});
    await paint(f.page);
    const get = (await f.requests('getArchive')).at(-1);
    assert.equal(get.payload.before,first);
    assert.equal((await f.data()).length,venue.length);
    await f.reply(get,{source:'Federal Reserve',through:points.at(-1).timestamp,points});
    await paint(f.page);
    const rows = await f.data();
    assert.equal(rows.length,77);
    assert.equal(rows[64].snapshot,true);
    assert.equal(rows[64].archiveSource,'Federal Reserve');
    assert.equal(rows[64].volume,undefined);
    assert.deepEqual(rows.slice(65),venue);
    assert.equal((await f.requests('getBars')).length,1);
    const ma = await f.page.evaluate(() => testChart.getIndicators({id:'tg_MA'})[0].result);
    near(ma[64].ma1,86.2,0.00001,'archived average');
    assert.equal(ma[65].ma1,undefined);
    assert.equal(ma[69].ma1,101);
    await f.page.evaluate(b=>tg.onBar(b),{...venue.at(-1),close:102});
    assert.equal((await f.data()).at(-1).close,102);
    await f.page.evaluate(()=>{ tg.navigateHistory(true); tg.setCandleType('area'); });
    await paint(f.page);
    await f.page.evaluate(()=>tg.setCandleType('candle_solid'));
    await f.load(B);
    assert.equal((await f.data())[0].archiveSource,undefined);
  }],
  ['hiding local history clears the same market immediately even when the exchange stays offline', async f => {
    await f.fail(await f.swap(A, DAY, true));
    const points = indexSamples('day',100);
    await f.reply((await f.requests('getArchive')).at(-1),
      {source:'Nikkei 225',through:points.at(-1).timestamp,points});
    await paint(f.page);
    assert.equal((await f.data()).length,100);
    const exchangeOnly = await f.swap(A, DAY, false);
    assert.equal((await f.data()).length,0);
    await f.fail(exchangeOnly, false);
    await paint(f.page);
    assert.equal((await f.data()).length,0);
    assert.equal((await f.requests('getArchive')).length,1);
  }],
  ['metal monthly averages, daily OHLC and live prices stay in separate runs', async f => {
    const req = await f.swap(A, {span:1,unit:'month'}, true);
    const venue = indexSamples('month', 6);
    const points = Array.from({length: 16}, (_,i) => ({
      timestamp: Date.UTC(1960, i, 1), close: 32+i,
      ...(i < 6 ? {} : {open: 31+i, high: 35+i, low: 30+i})
    }));
    await f.page.evaluate(() => tg.setIndicators([{name:'MA',calcParams:[5],pane:'main'}]));
    await f.reply(req,{bars:venue,hasMoreOlder:false});
    await paint(f.page);
    await f.reply((await f.requests('getArchive')).at(-1), {
      source:'Federal Reserve',monthlySource:'BIS',monthlyThrough:points[5].timestamp,
      earlierSource:'ECB',earlierThrough:points[10].timestamp,
      through:points.at(-1).timestamp,start:points[0].timestamp,breaks:[points[11].timestamp],partial:true,points
    });
    await paint(f.page);
    const rows = await f.data();
    assert.equal(rows[5].monthlyAverage,true);
    assert.equal(rows[5].archiveSource,'BIS');
    assert.equal(rows[5].snapshot,true);
    assert.equal(rows[6].archiveSource,'ECB');
    assert.equal(rows[10].archiveSource,'ECB');
    assert.equal(rows[11].archiveSource,'Federal Reserve');
    assert.equal(rows[6].snapshot,false);
    assert.equal(rows[6].open,37);
    assert.equal(rows[6].high,41);
    assert.equal(rows[11].breakBefore,true);
    assert.deepEqual(rows.slice(16),venue);
    const state = (await f.requests('historyState')).at(-1).payload;
    assert.equal(state.archivePartial,true);
    assert.equal(state.monthlyThrough,points[5].timestamp);
    assert.equal(state.earlierSource,'ECB');
    assert.equal(state.earlierThrough,points[10].timestamp);
    const ma = await f.page.evaluate(() => testChart.getIndicators({id:'tg_MA'})[0].result);
    assert.equal(ma[5].ma1,35);
    for (const i of [6,11,16]) assert.equal(ma[i].ma1,undefined);
  }],
  ['a narrow offline NIFTY chart leaves the high label below the wrapped source', async f => {
    await f.page.setViewportSize({width:360,height:540});
    await f.fail(await f.swap({...A, ticker:'xyz:NIFTY'}, DAY, true));
    const points = indexSamples('day',100,22500).map(({timestamp}) =>
      ({timestamp,open:22540,high:22753.20,low:22387.35,close:22720}));
    await f.reply((await f.requests('getArchive')).at(-1),
      {source:'NIFTY 50',through:points.at(-1).timestamp,points});
    await paint(f.page);
    await paint(f.page);
    const high = await f.page.evaluate(() =>
      testChart.getYAxes({paneId:'candle_pane'})[0].convertToPixel(22753.20));
    // Title and two rows of legend use 53 px. Allow room for the high marker above the wick.
    assert.ok(high >= 65, 'NIFTY high overlaps the second legend row at y=' + high);
  }],
  ['offline venue can show just a dated archive and a late reply cannot affect another target', async f => {
    const req = await f.swap(A, DAY, true);
    await f.fail(req);
    const get = (await f.requests('getArchive')).at(-1);
    assert.equal(get.payload.before,null);
    const points = indexSamples('day',100);
    const page = {source:'Federal Reserve',through:points.at(-1).timestamp,points};
    await f.reply(get,page);
    await paint(f.page);
    assert.equal((await f.data()).length,100);
    assert.equal((await f.requests('subscribeBar')).length,0);
    assert.equal((await f.requests('historyState')).at(-1).payload.venueFailure,'TRANSIENT');
    await f.fail(await f.swap(A, DAY, true));
    const late = (await f.requests('getArchive')).at(-1);
    await f.load(B);
    const original = await f.data();
    await f.reply(late,page);
    assert.deepEqual(await f.data(),original);
  }],
  ['automatic daily preview reads only the archive and cancels the original hourly timer', async f => {
    const req = await f.swap(A, HOUR);
    await f.page.evaluate(id => Native.onmessage({data:JSON.stringify({id, error:'limit',
      failureKind:'RATE_LIMITED',retryable:true,retryAfterMs:1200})}),req.id);
    await f.swap({...A,archiveLabel:'Broad USD archive'}, DAY, true, true);
    const points = indexSamples('day',100);
    await f.reply((await f.requests('getArchive')).at(-1),
      {source:'Federal Reserve',through:points.at(-1).timestamp,points});
    await paint(f.page);
    assert.equal((await f.data()).at(-1).archiveSource,'Federal Reserve');
    assert.equal(await f.page.evaluate(() => testChart.getStyles().candle.tooltip.title.template),
      'Broad USD archive · 1D · UTC');
    await f.page.waitForTimeout(1400);
    assert.equal((await f.requests('getBars')).length,1);
    assert.equal((await f.requests('subscribeBar')).length,0);
    await f.load(A);
    assert.equal((await f.requests('getBars')).length,2);
    assert.equal((await f.data()).at(-1).archiveSource,undefined);
  }],
  ['failed preview can retry the archive without a venue call or a stale reply', async f => {
    await f.swap(A, DAY, true, true);
    await f.fail((await f.requests('getArchive')).at(-1));
    const error = (await f.requests('dataState')).at(-1).payload;
    assert.equal(error.ready,false);
    assert.equal(error.automaticRetryInMs,null);
    await f.swap(A, DAY, true, true);
    const late = (await f.requests('getArchive')).at(-1);
    assert.equal((await f.requests('getBars')).length,0);
    await f.load(B);
    const original = await f.data();
    await f.reply(late,{source:'Federal Reserve',points:indexSamples('day',70)});
    assert.deepEqual(await f.data(),original);
  }],
  ['a rate limit keeps the archive visible and passes the venue deadline to the host', async f => {
    const req = await f.swap(A, DAY, true);
    const start = await f.page.evaluate(id => {
      const start = Date.now();
      Native.onmessage({data:JSON.stringify({id, error:'limit', failureKind:'RATE_LIMITED',
        retryable:true, retryAfterMs:60000})});
      return start;
    }, req.id);
    const points = indexSamples('day',100);
    await f.reply((await f.requests('getArchive')).at(-1),
      {source:'Federal Reserve',through:points.at(-1).timestamp,points});
    await paint(f.page);
    const state = (await f.requests('historyState')).at(-1).payload;
    assert.equal(state.venueFailure,'RATE_LIMITED');
    assert.ok(state.venueRetryAt >= start + 60000);
    assert.equal(state.count,100);
    assert.equal((await f.requests('getBars')).length,1);
    assert.equal((await f.requests('subscribeBar')).length,0);
  }],
  ['failed archive leaves live bars and reports the failure', async f => {
    const req = await f.swap(A,DAY,true);
    await f.reply(req,{bars:bars(125),hasMoreOlder:false});
    await paint(f.page);
    await f.fail((await f.requests('getArchive')).at(-1));
    await paint(f.page);
    assert.equal((await f.requests('historyState')).at(-1).payload.archiveFailed,true);
    assert.equal((await f.data()).at(-1).close,125);
    assert.equal((await f.requests('getBars')).length,1);
  }],
  ['history navigation walks sparse daily pages, lands at the oldest bar and returns to live', async f => {
    const make = (first, count) => Array.from({length:count}, (_,i) => ({
      ...bars(20)[0], timestamp:Date.UTC(2017,0,1+first+i)
    }));
    const range = () => f.page.evaluate(() => testChart.getVisibleRange());
    const req = await f.swap(B,DAY);
    await f.reply(req,{bars:make(2203,500),hasMoreOlder:true});
    await paint(f.page);
    await f.page.evaluate(()=>tg.navigateHistory(true));
    for (const [j, start, count] of [[2,1203,1000],[3,1200,3],[4,200,1000],[5,0,200]]) {
      await f.page.waitForFunction(n => requests.filter(r=>r.action==='getBars').length===n,j,{timeout:2500});
      const q = (await f.requests('getBars')).at(-1);
      assert.equal(q.payload.type,'forward');
      assert.equal(q.payload.timestamp,make(start+count,1)[0].timestamp);
      assert.equal(q.payload.limit,1000);
      await f.reply(q,{bars:make(start,count),hasMoreOlder:start>0});
    }
    await paint(f.page);
    await paint(f.page);
    const info = (await f.requests('historyState')).at(-1).payload;
    assert.deepEqual(info,{first:Date.UTC(2017,0,1),last:Date.UTC(2017,0,2703),count:2703,more:false,loading:false,failed:false,earlierEnd:null});
    assert.equal((await range()).from,0);
    assert.ok((await range()).to>12);
    await f.page.evaluate(()=>tg.navigateHistory(false));
    await paint(f.page);
    assert.ok((await range()).to>=2702);
    assert.equal((await f.requests('getBars')).length,5);
  }],
  ['a separate hourly archive never appends the latest live candle or refetches its first page', async f => {
    const rows = variedBars(Array.from({length:500},(_,i)=>10+i/100));
    const req = await f.swap(A,HOUR);
    await f.reply(req,{bars:rows,hasMoreOlder:true});
    await paint(f.page);
    await f.page.evaluate(()=>tg.navigateHistory(true));
    await paint(f.page);
    const cursor = (await f.requests('getBars')).at(-1);
    const earlierEnd = rows[0].timestamp - 45*86400000;
    await f.reply(cursor,{bars:[],hasMoreOlder:false,earlierEnd});
    await paint(f.page);
    assert.equal((await f.requests('historyState')).at(-1).payload.earlierEnd,earlierEnd);
    const previous = rows.map((r,i)=>({...r,timestamp:earlierEnd-(rows.length-i)*3600000}));
    const symbol = {...A,instId:A.instId+':'+earlierEnd};
    const subscriptions = (await f.requests('subscribeBar')).length;
    assert.equal(await f.page.evaluate(({symbol,previous})=>{
      const ok=tg.setMarket(symbol,{span:1,unit:'hour'},'1H',1,2,null,{bars:previous,hasMoreOlder:true});
      tg.setDrawings({...symbol,drawings:[]});
      return ok;
    },{symbol,previous}),true);
    await paint(f.page);
    assert.equal((await f.requests('subscribeBar')).length,subscriptions);
    assert.equal((await f.requests('getBars')).length,2);
    assert.equal((await f.requests('historyState')).at(-1).payload.earlierEnd,null);
    await f.page.evaluate(row=>tg.onBar(row),rows.at(-1));
    assert.deepEqual((await f.data()).map(r=>r.timestamp),previous.map(r=>r.timestamp));
    await f.page.evaluate(()=>tg.navigateHistory(true));
    await paint(f.page);
    const next = (await f.requests('getBars')).at(-1);
    assert.equal(next.payload.timestamp,previous[0].timestamp);
    await f.reply(next,{bars:[],hasMoreOlder:false});
    const live = await f.swap(A,HOUR);
    await f.reply(live,{bars:rows,hasMoreOlder:true});
    await paint(f.page);
    assert.equal((await f.requests('subscribeBar')).length,subscriptions+1);
    assert.equal((await f.data()).at(-1).timestamp,rows.at(-1).timestamp);
  }],
  ['history navigation respects intraday budgets, interruptions and stale replies', async f => {
    const rows = variedBars(Array.from({length:500},(_,i)=>10+i/100));
    const req = await f.swap(A,HOUR);
    await f.reply(req,{bars:rows,hasMoreOlder:true});
    await paint(f.page);
    await f.page.evaluate(()=>tg.navigateHistory(true));
    await paint(f.page);
    const earlier = (await f.requests('getBars')).at(-1);
    assert.equal(earlier.payload.type,'forward');
    const page = rows.map(b=>({...b,timestamp:b.timestamp-500*3600000}));
    await f.reply(earlier,{bars:page,hasMoreOlder:true});
    await paint(f.page);
    assert.equal((await f.requests('getBars')).length,2);
    await f.page.evaluate(()=>tg.navigateHistory(true));
    await paint(f.page);
    const stale = (await f.requests('getBars')).at(-1);
    await f.index(INDEX,'day',indexSamples('day',3653));
    await f.reply(stale,{bars:[],hasMoreOlder:false});
    await f.page.evaluate(()=>tg.navigateHistory(true));
    await paint(f.page);
    assert.equal((await f.requests('getBars')).length,3);
    assert.equal((await f.requests('historyState')).at(-1).payload.count,3653);
    assert.equal((await f.page.evaluate(()=>testChart.getVisibleRange())).from,0);
    assert.deepEqual((await f.data()).map(r=>r.close),indexSamples('day',3653).map(r=>r.close));
    await f.page.evaluate(()=>tg.navigateHistory(false));
    await paint(f.page);
    assert.ok((await f.page.evaluate(()=>testChart.getVisibleRange())).to>=3652);
  }],
  ['weekly public readings stay close-only and use weekly counts for month candles', async f => {
    const symbol = indexSymbol('REF_EIA_WTI');
    const weekly = indexSamples('week', 900).map(({timestamp,close}) => ({timestamp,close}));
    await f.index(symbol, 'week', weekly);
    const marks = () => f.page.evaluate(() => testChart.getStyles().candle.priceMark.last.show);
    const legend = () => f.page.evaluate(() => testChart.getStyles().candle.tooltip.legend.template);
    assert.deepEqual((await legend()).map(row=>row.value), ['{close}']);
    await f.page.evaluate(()=>tg.navigateHistory(true));
    await paint(f.page);
    assert.equal(await marks(), false);
    assert.deepEqual(await f.page.evaluate(() => {
      const row = testChart.getStyles().candle.tooltip.legend.template;
      return [row({next:null}).length, row({next:{}}).length];
    }), [0, 1]);
    await f.page.evaluate(()=>tg.navigateHistory(false));
    await paint(f.page);
    assert.equal(await marks(), true);
    await f.index(symbol, 'month', indexSamples('month', 50).map(p=>({...p, samples:'4w'})));
    assert.equal((await legend()).at(-1).value, '{samples}');
    assert.equal((await f.requests('getBars')).length, 0);
    await f.load(A);
    assert.equal(await marks(), true);
  }],
  ['all eight indices run supported studies together and never request exchange data', async f => {
    const page = f.page;
    await page.setViewportSize({width:360,height:447});
    for (const name of ['BTC.D','ETH.D','USDT.D','TOTAL','TOTAL2','TOTAL3','OTHERS','OTHERS.D']) {
      const symbol = indexSymbol(name);
      for (const unit of ['day','week','month']) {
        const samples = indexSamples(unit, unit === 'month' ? 9 : unit === 'week' ? 35 : 241,
          name.endsWith('.D') ? 8.25 : name === 'TOTAL' ? 1650 : 643);
        const enabled = unit === 'month' ? studies.filter(s => ['MA','EMA','SAR','RSI','KDJ'].includes(s.name)) : studies;
        const want = unit === 'day' ? ['MA','EMA','BOLL','MACD','RSI'] : enabled.map(s => s.name).filter(n => n !== 'OBV' && n !== 'VOL');
        await f.index(symbol,unit,samples);
        await page.evaluate(spec => {tg.setIndicators(spec); tg.setCandleType('candle_solid');},enabled);
        await paint(page);
        await paint(page);
        const result = await page.evaluate(() => {
          const c = testChart, styles = c.getStyles().candle, axis = c.getXAxisPane().getXAxisComponent();
          return {
            kind: styles.type, labels: styles.tooltip.legend.template.map(x => x.value),
            title: styles.tooltip.title.template, zone: c.getTimezone(),
            volume: c.getDataList().some(row => 'volume' in row), ticks: axis.getTicks(),
            main: c.getSize('candle_pane','main').height,
            studies: c.getIndicators().map(i => ({name:i.name, valid:Object.values(i.result.at(-1) || {}).some(Number.isFinite),
              height:c.getSize(i.paneId,'main').height})),
          };
        });
        const key = name + ' ' + unit;
        assert.deepEqual(result.studies.map(i=>i.name).sort(),want.sort(),key);
        assert.ok(result.studies.every(i=>i.valid && i.height > 0) && result.main > 140, key + ' visible results');
        assert.equal(result.kind, unit === 'day' ? 'area' : 'candle_solid');
        assert.equal(result.zone,'UTC');
        assert.ok(result.title.startsWith(symbol.displayLabel));
        assert.deepEqual(result.labels, unit === 'day' ? ['{close}'] : ['{open}','{high}','{low}','{close}','{samples}d']);
        assert.equal(result.volume,false);
        assert.ok(result.ticks.length >= 2 && result.ticks.every(t=>samples.some(s=>s.timestamp===t.value)), key + ' real ticks');
      }
    }
    for (const action of ['getBars','subscribeBar','unsubscribeBar']) assert.equal((await f.requests(action)).length,0);
    assert.equal((await f.requests('dataState')).filter(m=>m.payload.ready).length,24);
  }],
  ['index auto-fit uses the available width after rotation and respects manual zoom', async f => {
    const page=f.page;
    async function resize(width,height) {
      await page.setViewportSize({width,height});
      await page.evaluate(()=>tg.resize());
      await paint(page);
      await paint(page);
      return page.evaluate(()=>testChart.getBarSpace().bar);
    }
    await resize(360,447);
    await f.index(INDEX,'week',indexSamples('week',35));
    const before = await page.evaluate(()=>testChart.getBarSpace().bar);
    const after = await resize(640,320);
    assert.ok(after > before * 1.65, 'rotating must refit the weekly plot');
    await page.evaluate(()=>testChart.setBarSpace(22));
    assert.equal(await resize(360,447),22);
  }],
  ['index drawing uses the resized WebView even before the native resize callback', async f => {
    const page = f.page;
    const samples = indexSamples('week', 40);
    await f.index(INDEX, 'week', samples);
    // Keep the height fixed. The WebView can grow before Compose calls tg.resize().
    await page.setViewportSize({width:840, height:700});
    await paint(page);
    await paint(page);
    const point = await page.evaluate(() => {
      tg.startDrawing('segment', true);
      return testChart.getOverlays({groupId:'tg'})[0].points[0];
    });
    assert.ok(point.dataIndex >= 0 && point.dataIndex < samples.length, 'the first point must land on the series');
    assert.equal(point.timestamp, samples[point.dataIndex].timestamp);
    await page.setViewportSize({width:360, height:700});
    await paint(page);
    await paint(page);
    const result = await page.evaluate(() => {
      const current = testChart.getOverlays({groupId:'tg'})[0].points[0];
      const cursor = testChart.getChartStore().getCrosshair();
      const expected = testChart.convertToPixel(current, {paneId:'candle_pane'});
      return {current, x:cursor.x, y:cursor.y, expected};
    });
    assert.deepEqual(result.current, point);
    near(result.x, result.expected.x, 0.5, 'the cursor must follow the same date');
    near(result.y, result.expected.y, 0.5, 'the cursor must follow the same price');
  }],
  ['the shared renderer restores the trading chart and never reuses an index drawing or settings', async f => {
    const page=f.page;
    await f.load(B);
    const initial = await page.evaluate(()=>{testChart.setBarSpace(11); return testChart.getTimezone();});
    const daily=indexSamples('day',100);
    const anchor={timestamp: daily[42].timestamp, value: daily[42].close};
    const drawings=[{name:'horizontalStraightLine', points:[anchor], lock:true, mode:'normal'}];
    for (const [unit,samples] of [['day',daily],['week',indexSamples('week',15)],['month',indexSamples('month',4)]]) {
      await f.index(INDEX,unit,samples,drawings);
      const point=await page.evaluate(()=>testChart.getOverlays({groupId:'tg'})[0]?.points[0]);
      assert.equal(point.timestamp,anchor.timestamp);
      assert.equal(point.value,anchor.value);
    }
    const btc=indexSymbol('BTC.D');
    await f.index(btc,'day',indexSamples('day',100,55));
    await page.evaluate(({symbol,drawings})=>tg.setDrawings({...symbol,drawings}),{symbol:INDEX,drawings});
    assert.equal(await page.evaluate(()=>testChart.getOverlays({groupId:'tg'}).length),0);
    await f.load(B);
    await page.evaluate(spec=>tg.setIndicators(spec), studies);
    await paint(page);
    const restored=await page.evaluate(()=>({
      zone:testChart.getTimezone(), bar:testChart.getBarSpace().bar, offset:testChart.getOffsetRightDistance(),
      labels:testChart.getStyles().candle.tooltip.legend.template.map(x=>x.value),
      indicators:testChart.getIndicators().map(i=>i.name), symbol:testChart.getSymbol().ticker,
    }));
    assert.equal(restored.zone,initial);
    assert.equal(restored.symbol,B.ticker);
    assert.equal(restored.bar,11);
    assert.equal(restored.offset,88);
    assert.deepEqual(restored.labels,['{open}','{high}','{low}','{close}']);
    assert.deepEqual(restored.indicators.sort(),studies.map(s=>s.name).sort());
    assert.equal((await f.requests('subscribeBar')).length,2);
  }],
  ['late trading replies and live events do not change a local snapshot or a corrected reading', async f => {
    const late=await f.swap(A), rows=indexSamples('day',7);
    await f.index(INDEX,'day',rows);
    await f.reply(late,{bars:bars(900),hasMoreOlder:true});
    await f.page.evaluate(b=>tg.onBar(b),bars(777)[0]);
    assert.equal((await f.data()).at(-1).close,rows.at(-1).close);
    rows.at(-1).close=619.77;
    await f.index(INDEX,'day',rows);
    assert.equal((await f.data()).at(-1).close,619.77);
    assert.equal((await f.requests('getBars')).length,1);
    assert.equal((await f.requests('subscribeBar')).length,0);
  }],
  ...[B, INDEX].map(symbol => [symbol.ticker + ' step tools accept the precision cursor, save and restore with style', async f => {
    const catalogue = readFileSync(path.resolve(__dirname,
      '../feature/chart/src/main/kotlin/com/neatcode/tabgreater/feature/chart/DrawingCatalogue.kt'), 'utf8');
    const offered = Array.from(catalogue.matchAll(/DrawingTool\("([^"]+)",([^\n]*)/g))
      .filter(m => !m[2].includes('offered = false')).map(m => m[1]);
    assert.equal(offered.length, 30);
    if (symbol === INDEX) await f.index(symbol, 'week', indexSamples('week', 35));
    else await loadBars(f, B, variedBars(Array.from({ length: 140 }, (_, i) => 50 + Math.sin(i / 8))));
    const page = f.page;
    await page.evaluate(b => { tg.setDrawings({ ...b, drawings: [] }); tg.setMagnet('none'); }, symbol);
    const steps = offered.filter(n => n !== 'brush' && n !== 'anyWaves');
    for (const name of steps) {
      const state = await page.evaluate(async name => {
        function tick() { return new Promise(resolve => requestAnimationFrame(resolve)); }
        function event(type,x,y) {
          const target = document.querySelector('#chart');
          const t = new Touch({identifier:1, target, clientX:x,clientY:y});
          target.dispatchEvent(new TouchEvent(type, {touches:type === 'touchend'?[]:[t],changedTouches:[t],bubbles:true,cancelable:true}));
        }
        tg.startDrawing(name,true);
        const o = testChart.getOverlays({groupId:'tg'}).find(o => o.isDrawing());
        if (!o) return null;
        const firstStep = o.currentStep;
        tg.setDraftStyle(o.id,{color:4,width:3,dashed:true});
        if (o.currentStep !== firstStep) throw Error('Styling placed a point: ' + name);
        const required = o.totalStep - 1;
        for (let i=0; i<Math.min(required,12); i++) {
          event('touchstart',100,386);
          event('touchmove',i===0?18:130,i===0?340:(i%2===0?331:478));
          event('touchend',0,0);
          await tick();
          tg.placePoint();
          await tick();
        }
        if (name==='simpleAnnotation'||name==='simpleTag') tg.setDrawingText(o.id,'Annotation #1');
        if (o.tgStyle?.color!==4 || o.tgStyle.width!==3 || !o.tgStyle.dashed) {
          throw Error('The live style was lost when finishing: ' + name);
        }
        const store = testChart.getChartStore();
        if (store.getClickOverlayInfo().overlay || store.getHoverOverlayInfo().overlay) {
          throw Error('A completed drawing still has handles: ' + name);
        }
        // Select explicitly for the style/restore sweep. The real touch route is exercised below.
        store.setClickOverlayInfo({paneId:'candle_pane',overlay:o,figureType:'point',figureIndex:0,figure:null},
          overlay=>overlay.onSelected({overlay}),()=>false);
        tg.setDrawingStyle(o.id,{color:3,width:2,dashed:true});
        await tick();
        return {step:o.currentStep,count:o.points.length,required,style:o.tgStyle};
      },name);
      assert.equal(state?.step,-1,name+' did not finish: '+JSON.stringify(state));
      assert.ok(state.count >= state.required,name+' lost an anchor');
      assert.equal(state.style?.width,2,name+' style did not apply');
    }
    await page.waitForFunction(count => requests.filter(m=>m.action==='drawingsChanged').at(-1)?.payload.drawings.length===count, steps.length);
    const saved = await page.evaluate(()=>requests.filter(m=>m.action==='drawingsChanged').at(-1).payload);
    assert.deepEqual(saved.drawings.map(o=>o.name).sort(),[...steps].sort());
    await page.evaluate(s=>{tg.clearDrawings();tg.setDrawings(s);tg.setTheme('light','#fafbf9');},saved);
    await paint(page);
    const restored = await page.evaluate(()=>testChart.getOverlays({groupId:'tg'}).map(o=>[o.name,o.tgStyle?.width]));
    assert.deepEqual(restored.sort(),steps.map(n=>[n,2]).sort());
  }]),
  ['open interest follows samples, clamps gaps, updates and clears on a price source change', async f => {
    const series = bars(200), t = series[0].timestamp;
    await loadBars(f, B, series);
    const p=f.page;
    const oi=()=>p.evaluate(()=>testChart.getIndicators({id:'futures_oi'})[0]?.result?.map(r=>r.oi??null) ?? []);
    await p.evaluate(t => tg.setInterest([[t,12],[t+1000,13],[t+7200000,14]],3600000),t);
    await paint(p);
    assert.deepEqual(await oi(),[13,null,14]);
    await p.evaluate(t => {tg.setIndicators([{ name:'VOL',calcParams:[5,10,20],pane:'sub'}]);
      tg.setInterest([[t+3600000,23],[t+7200000,26]],3600000);},t);
    await paint(p);
    assert.deepEqual(await oi(),[null,23,26]);
    const changed = await f.swap({...B,instId:B.instId+':MARK',displayLabel:'BTC/USDT.P · Mark'});
    assert.equal((await f.data()).length,0);
    assert.deepEqual(await oi(),[]);
    await f.reply(changed,{bars:bars(201),hasMoreOlder:false});
    await paint(p);
    assert.equal((await f.data()).at(-1).close,201);
  }],
  ['opening OI next to volume on a short landscape chart cannot starve candles or freeze resize', async f => {
    const p = f.page;
    const series = variedBars(Array.from({ length: 160 }, (_, i) => 47000 + Math.sin(i / 10) * 500));
    const samples = series.map((b, i) => [b.timestamp, 2197 + Math.sin(i / 6) * 2.5]);
    await p.setViewportSize({ width: 640, height: 167 });
    await loadBars(f, B, series);
    await p.evaluate(() => tg.setIndicators([{ name:'VOL', calcParams:[5,10,20], pane:'sub' }]));
    await paint(p);
    await paint(p);
    await p.evaluate(samples => tg.setInterest(samples, 3600000), samples);
    for (const height of [167, 215, 447, 167, 134, 215]) {
      await p.setViewportSize({ width: height > 300 ? 360 : 640, height });
      await p.evaluate(() => tg.resize());
      await paint(p);
      await paint(p);
      const state = await p.evaluate(() => {
        const sizes = ['candle_pane','tg_sub_VOL','futures_interest'].map(id => testChart.getSize(id));
        const ticks = testChart.getYAxes({paneId:'futures_interest'})[0].getTicks().map(t => t.text);
        return { sizes, ticks };
      });
      assert.ok(state.sizes[0].height >= 64 && state.sizes.every(s => s.width > 0 && s.height >= 20),
        `bad pane sizes at ${height}px: ${JSON.stringify(state.sizes)}`);
      assert.equal(new Set(state.ticks).size, state.ticks.length, 'adjacent OI axis labels must differ');
    }
  }],
  ['a crowded chart never prints a high over the OHLC legend and restores it when resized', async f => {
    await loadBars(f, B, variedBars(Array.from({ length: 60 }, (_, i) => 16 + Math.sin(i / 10))));
    for (const [height, visible] of [[121, false], [447, true], [120, false], [360, true]]) {
      await f.page.setViewportSize({ width: 320, height });
      await f.page.evaluate(() => tg.resize());
      await paint(f.page);
      await paint(f.page);
      assert.equal(await f.page.evaluate(() => testChart.getStyles().candle.priceMark.high.show), visible);
    }
  }],
  ['time ticks remain legible on a scrolling narrow chart without losing date digits', async f => {
    await f.page.setViewportSize({ width: 360, height: 447 });
    await loadBars(f, B, variedBars(Array.from({ length: 500 }, (_, i) => 5367 + Math.sin(i / 10))));
    for (const distance of [null, 0, 19, 51, 35, -44]) {
      if (distance === 0) await f.page.setViewportSize({ width: 320, height: 360 });
      if (distance) await f.page.evaluate(d => testChart.scrollByDistance(d), distance);
      await paint(f.page);
      const { ticks, width } = await f.page.evaluate(() => {
        const axis = testChart.getXAxisPane().getXAxisComponent();
        const ctx = document.createElement('canvas').getContext('2d');
        ctx.font = 'normal 10px Roboto, "Helvetica Neue", sans-serif';
        const ticks = axis.getTicks().map(t => ({ x: t.coord, half: ctx.measureText(t.text).width / 2 }));
        return { ticks, width: axis.getBounding().width };
      });
      assert.ok(ticks.length > 0, 'at least one time label remains');
      assert.ok(ticks.every(t => t.x >= t.half && t.x + t.half <= width));
    }
  }],
  ['a 31-day monthly bar includes the final open interest sample of its month', async f => {
    const series = bars(200).map((b,i)=>({...b,timestamp: Date.UTC(2026, i, 1)}));
    await loadBars(f,B,series);
    await f.page.evaluate(()=>tg.setInterest([[Date.UTC(2026,0,31),33],[Date.UTC(2026,2,31),72]],30*86400000));
    await paint(f.page);
    assert.deepEqual(await f.page.evaluate(()=>testChart.getIndicators({id:'futures_oi'})[0].result.map(r=>r.oi??null)),[33,null,72]);
  }],
  ...[B, INDEX].map(symbol => [symbol.ticker + ' rotation keeps a styled precision point at its date and value', async f => {
    const page=f.page;
    const resize=async(width,height)=>{
      await page.setViewportSize({width,height});
      await page.evaluate(()=>tg.resize());
      await paint(page); await paint(page); await paint(page);
    };
    const draft=()=>page.evaluate(()=>{
      const o=testChart.getOverlays({groupId:'tg'})[0];
      return {id:o.id,step:o.currentStep,points:o.points,style:o.tgStyle};
    });
    const expectCursor=async()=>{
      const {x,y,cx,cy,price,value}=await page.evaluate(()=>{
        const o=testChart.getOverlays({groupId:'tg'})[0], tip=o.points.at(-1);
        const cursor=testChart.getChartStore().getCrosshair();
        const {x,y}=testChart.convertToPixel(tip,{paneId:'candle_pane'});
        const price=testChart.getYAxes({paneId:'candle_pane'})[0].convertFromPixel(cursor.y);
        return {x,y,cx:cursor.x,cy:cursor.y,price,value:tip.value};
      });
      near(cx,x,0.5,'cursor and active point must share the same date');
      near(cy,y,0.5,'cursor must track the active point vertically');
      near(price,value,Math.abs(value)*1e-8,'the cursor price must equal the point that will be saved');
    };
    await page.setViewportSize({width:840,height:360});
    if(symbol===INDEX) await f.index(symbol,'week',indexSamples('week',40));
    else await loadBars(f,B,variedBars(Array.from({length:180},(_,i)=>50+Math.sin(i/8))));
    await page.evaluate(b=>{
      tg.setDrawings({...b,drawings:[]});
      tg.setMagnet('none');
      tg.startDrawing('segment',true);
    },symbol);
    await paint(page);
    const first=await draft();
    if (symbol === B) {
      const bar=await page.evaluate(()=>testChart.getDataList().at(-1));
      const range=()=>page.evaluate(()=>testChart.getYAxes({paneId:'candle_pane'})[0].getRange().realTo);
      const before=await range();
      await page.evaluate(latest=>tg.onBar({...latest,high:latest.high*1.15}),bar);
      await paint(page); await paint(page);
      assert.ok(await range()>before,'the live bar must expand the price scale in this fixture');
      assert.deepEqual(await draft(),first,'a new live range cannot move the point');
      await expectCursor();
    }
    await resize(360,650);
    assert.deepEqual(await draft(),first,'rotating must not re-price a pending first point');
    await expectCursor();
    await page.evaluate(()=>tg.placePoint());
    await resize(840,360);
    assert.deepEqual(await draft(),{...first,step:2},'a resize must not set the next point');
    await expectCursor();
    const session=await page.context().newCDPSession(page);
    for (const [type,touchPoints] of [['touchStart',[{x:170,y:210}]],['touchMove',[{x:325,y:249}]],['touchEnd',[]]]) {
      await session.send('Input.dispatchTouchEvent',{type,touchPoints});
      await paint(page);
    }
    const style={color:4,width:3,dashed:true};
    await page.evaluate(([id,s])=>tg.setDraftStyle(id,s),[first.id,style]);
    const aimed=await draft();
    assert.equal(aimed.step,2);
    assert.equal(aimed.points.length,2);
    assert.deepEqual(aimed.style,style);
    await resize(360,650);
    await page.evaluate(()=>tg.setScale('log'));
    await paint(page); await paint(page); await paint(page);
    assert.deepEqual(await draft(),aimed,'layout and log scaling must leave both anchors untouched');
    await expectCursor();
    await page.evaluate(()=>tg.previousPoint());
    assert.deepEqual(await draft(),{...first,style},'previous point must preserve the exact price');
    await expectCursor();
    await page.evaluate(()=>tg.placePoint());
    await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x:100,y:180}]});
    await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x:180,y:237}]});
    await session.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
    await paint(page);
    const final=await draft();
    assert.equal(final.points.length,2);
    await resize(840,360);
    await expectCursor();
    await page.evaluate(()=>tg.placePoint());
    assert.deepEqual(await draft(),{...final,step:-1},'confirmation must commit the exact preview after a resize');
  }]),
  ...[B, INDEX].map(symbol => [symbol.ticker + ' live styling preserves the cursor and commits once with the final point', async f => {
    const page = f.page;
    if (symbol === INDEX) await f.index(symbol, 'week', indexSamples('week', 70));
    else await loadBars(f, B, variedBars(Array.from({ length: 140 }, (_, i) => 50 + Math.sin(i / 8))));
    await page.evaluate(b => {
      tg.setDrawings({ ...b, drawings: [] });
      tg.setMagnet('none');
      tg.startDrawing('segment', true);
    }, symbol);
    const state = async () => {
      await paint(page);
      return (await f.requests('drawingState')).at(-1).payload;
    };
    const style = (id, s) => page.evaluate(([id,s]) => tg.setDraftStyle(id, s), [id, s]);
    const overlays = () => page.evaluate(() => testChart.getOverlays({groupId:'tg'}).map(o => ({
      points:o.points.map(({timestamp,value})=>({timestamp,value})), style:o.tgStyle, stroke:o.styles?.line
    })));
    const start = await state();
    assert.ok(start.draftId);
    assert.equal(start.draftStyle,null);
    const gold = { color:3, width:1, dashed:false };
    await style(start.draftId, gold);
    assert.deepEqual(await state(),{...start,draftStyle:gold});
    await page.evaluate(()=>tg.cancelDrawing());
    assert.equal((await state()).canUndo,false);
    await page.evaluate(()=>tg.startDrawing('segment',true));
    const next = await state();
    assert.notEqual(next.draftId,start.draftId);
    await style(start.draftId, gold);
    await style(next.draftId, {...gold,width:0});
    await style(next.draftId, {...gold,color:6});
    assert.deepEqual(await state(),next,'a new drawing must ignore stale or invalid choices');
    await style(next.draftId, gold);
    await page.evaluate(()=>tg.placePoint());
    const session = await page.context().newCDPSession(page);
    for (const [type,touchPoints] of [['touchStart',[{x:100,y:260}]],['touchMove',[{x:170,y:380}]],['touchEnd',[]]]) {
      await session.send('Input.dispatchTouchEvent',{type,touchPoints});
      await paint(page);
    }
    const before = await state();
    assert.equal(before.step,2);
    assert.deepEqual(before.draftStyle,gold);
    const [preview] = await overlays();
    assert.equal(preview.points.length,2);
    const final = {color:4, width:4, dashed:true};
    await style(next.draftId, {...gold,width:4});
    await style(next.draftId, final);
    await page.waitForTimeout(190);
    assert.deepEqual(await state(),{...before,draftStyle:final});
    const [updated] = await overlays();
    assert.deepEqual(updated.points,preview.points);
    assert.notEqual(updated.stroke.color,preview.stroke.color);
    assert.equal(updated.stroke.size,4);
    assert.equal(updated.stroke.style,'dashed');
    assert.equal((await f.requests('drawingsChanged')).length,0,'draft choices must not reach storage');
    await page.evaluate(()=>tg.placePoint());
    assert.equal((await state()).draftId,null);
    await style(next.draftId, gold);
    await page.waitForFunction(()=>requests.some(r=>r.action==='drawingsChanged'));
    const saves = await f.requests('drawingsChanged');
    assert.equal(saves.length,1);
    const [saved] = saves[0].payload.drawings;
    assert.deepEqual(saved.style,final);
    assert.deepEqual(saved.points,preview.points);
    await page.evaluate(()=>tg.undoDrawing());
    assert.deepEqual(await overlays(),[],'one undo should remove the entire styled line');
    assert.equal((await state()).canUndo,false);
    await page.evaluate(()=>tg.redoDrawing());
    const [restored] = await overlays();
    assert.deepEqual(restored.points,preview.points);
    assert.deepEqual(restored.style,final);
    await page.evaluate(()=>tg.startDrawing('simpleTag',true));
    const tag = await state();
    assert.equal(tag.draftStyle?.dashed,true,'the style control must match the default dashed stem');
    await page.evaluate(()=>tg.startDrawing('brush',true));
    const brush = await state();
    await style(brush.draftId,final);
    await page.touchscreen.tap(155,260);
    const retry = await state();
    assert.equal(retry.tool,'brush','a tap without a stroke keeps the brush armed');
    assert.deepEqual(retry.draftStyle,final,'a stray tap should not reset the brush style');
    await page.evaluate(()=>tg.cancelDrawing());
    assert.deepEqual(await overlays(),[restored]);
  }]),
  ...[B, INDEX].map(symbol => [symbol.ticker + ' direct taps, endpoint/body drags, precision, waves, brush, styles and history', async f => {
    const page = f.page;
    if (symbol === INDEX) await f.index(symbol, 'day', indexSamples('day', 140));
    else await loadBars(f, B, variedBars(Array.from({ length: 140 }, (_, i) => 1.34 + 0.012 * Math.sin(i / 8))));
    await page.evaluate(b => { tg.setDrawings({ ...b, drawings: [] }); tg.setMagnet('none'); }, symbol);
    const overlays = () => page.evaluate(() => testChart.getOverlays({ groupId: 'tg' }).map(o => ({
      points: o.points, step: o.currentStep, style: o.tgStyle, name: o.name, lock: o.lock, id: o.id,
    })));
    const pixel = p => page.evaluate(p => testChart.convertToPixel(p, {paneId: 'candle_pane'}), p);
    const session = await page.context().newCDPSession(page);
    const touch = async (type, ...points) => {
      await session.send('Input.dispatchTouchEvent', {
        type: 'touch' + type, touchPoints: points.map(([x, y], id) => ({x, y, id})),
      });
      await paint(page);
    };
    const drag = async (x,y,dx,dy,end = 'End') => {
      await touch('Start',[x,y]);
      await touch('Move',[x+dx/2,y+dy/2]); await touch('Move',[x+dx,y+dy]);
      await touch(end);
    };
    const start = async (name, precise = true) => {
      await page.evaluate(([n,p])=>tg.startDrawing(n,p),[name,precise]); await paint(page);
    };
    await start('segment',false);
    await page.touchscreen.tap(118,260); await page.touchscreen.tap(260,260); await paint(page);
    const [line] = await overlays();
    assert.equal(line.step,-1,'two quick taps should complete');
    const end = await pixel(line.points[1]);
    const selectLine = async row => {
      const [a,b] = await Promise.all(row.points.map(pixel));
      await page.touchscreen.tap((a.x+b.x)/2,(a.y+b.y)/2);
      await paint(page);
    };
    const drawingState = async () => (await f.requests('drawingState')).at(-1).payload;
    const expectClean = async () => {
      await paint(page);
      const state = await drawingState();
      assert.equal(state.selectedId,null);
      assert.equal(state.editingPoint,-1);
      assert.equal(state.drawing,false);
      assert.deepEqual(await page.evaluate(()=>{
        const store=testChart.getChartStore();
        return [store.getClickOverlayInfo(),store.getHoverOverlayInfo(),store.getPressedOverlayInfo()].map(i=>!!i.overlay);
      }),[false,false,false],'click, hover and pressed handles must all be gone');
    };
    await expectClean();
    await selectLine(line);
    assert.equal((await drawingState()).pointCount,2);
    await page.touchscreen.tap(96,395);
    await expectClean();
    await selectLine(line);
    await drag(end.x,end.y+15,-20,50,'Cancel');
    assert.deepEqual((await overlays())[0].points,line.points);
    await drag(end.x,end.y+15,-20,50);
    const [adjusted] = await overlays();
    assert.deepEqual(adjusted.points[0],line.points[0]);
    assert.notEqual(adjusted.points[1].value,line.points[1].value);
    const u = await pixel(adjusted.points[0]), v = await pixel(adjusted.points[1]);
    // Grabbing just off the stroke is common when a finger obscures a thin line.
    await drag((u.x+v.x)/2,(u.y+v.y)/2 + 13,-15,30);
    const [moved] = await overlays();
    assert.notEqual(moved.points[0].value,adjusted.points[0].value);
    assert.notEqual(moved.points[1].value,adjusted.points[1].value);
    const style = {color: 2, width: 3, dashed: true};
    await page.evaluate(([id,s])=>tg.setDrawingStyle(id,s),[line.id,style]);
    assert.deepEqual((await overlays())[0].style,style);
    await page.evaluate(()=>tg.removeSelectedDrawing());
    await paint(page);
    assert.equal((await overlays()).length,0);
    await page.evaluate(()=>tg.undoDrawing());
    assert.deepEqual((await overlays())[0].style,style);
    await page.evaluate(()=>tg.redoDrawing());
    assert.equal((await overlays()).length,0);
    await start('segment');
    const [initial] = await overlays();
    assert.equal(initial.points.length,1);
    await drag(45,500,40,-65);
    const [aimed] = await overlays();
    assert.equal(aimed.step,1);
    assert.notEqual(aimed.points[0].value,initial.points[0].value);
    await page.touchscreen.tap(58,410);
    await drag(90,465,70,120);
    const [preview] = await overlays();
    assert.equal(preview.step,2);
    assert.equal(preview.points.length,2);
    assert.deepEqual(preview.points[0],aimed.points[0]);
    await page.evaluate(()=>tg.previousPoint());
    assert.equal((await overlays())[0].step,1);
    await page.evaluate(()=>tg.placePoint());
    await page.evaluate(()=>tg.placePoint());
    assert.equal((await overlays())[0].step,2,'a repeated confirmation must not finish an invisible segment');
    const spacing = await page.evaluate(() => testChart.getBarSpace().bar);
    await touch('Start',[100,350]);await touch('Start',[100,350],[200,350]);
    await touch('Move',[90,350],[240,350]);await touch('End');
    assert.ok(await page.evaluate(() => testChart.getBarSpace().bar) > spacing, 'pinching must zoom while placing');
    assert.equal((await overlays())[0].step,2);
    await drag(175,450,50,45); await page.evaluate(()=>tg.placePoint());
    assert.equal((await overlays())[0].step,-1);
    await expectClean();
    const [closed] = await overlays();
    await selectLine(closed);
    const tip = await pixel(closed.points[1]);
    await page.touchscreen.tap(tip.x,tip.y);
    await paint(page);
    assert.equal((await drawingState()).editingPoint,1);
    await drag(90,470,40,-65);
    await page.waitForTimeout(185);
    const saved = (await f.requests('drawingsChanged')).at(-1).payload.drawings;
    assert.deepEqual(saved[0].points, closed.points.map(({timestamp,value})=>({timestamp,value})),
       'the preview is not a saved edit, even after the persistence timer');
    const [edit1] = await overlays();
    assert.deepEqual(edit1.points[0],closed.points[0]);
    assert.notEqual(edit1.points[1].value,closed.points[1].value);
    await drag(60,200,30,-25,'Cancel');
    assert.deepEqual((await overlays())[0].points,edit1.points);
    await page.evaluate(()=>tg.cancelPointEdit());
    await expectClean();
    assert.deepEqual((await overlays())[0].points,closed.points);
    await selectLine(closed);
    await page.evaluate(()=>tg.editPoint(-1));
    await paint(page);
    assert.equal((await drawingState()).editingPoint,0);
    await page.evaluate(()=>tg.editPoint(1));
    await drag(98,355,-19,-25); await drag(102,360,40,-27);
    const [edit2] = await overlays();
    assert.deepEqual(edit2.points[0],closed.points[0]);
    assert.notEqual(edit2.points[1].value,closed.points[1].value);
    await page.evaluate(()=>tg.applyPointEdit());
    await expectClean();
    const coords = row => row.points.map(({timestamp,value})=>({timestamp,value}));
    await page.evaluate(()=>tg.undoDrawing());
    assert.deepEqual(coords((await overlays())[0]),coords(closed),'a multi-drag edit is one undo step');
    await page.evaluate(()=>tg.redoDrawing());
    assert.deepEqual(coords((await overlays())[0]),coords(edit2));
    await selectLine(edit2);
    await page.evaluate(()=>tg.editPoint(0));
    await drag(116,692,12,-32);
    const [offset] = await overlays();
    assert.notEqual(offset.points[0].value,edit2.points[0].value,'use the axis area as a touch pad');
    assert.deepEqual(coords(offset)[1],coords(edit2)[1]);
    await page.touchscreen.tap(159,692);
    await expectClean();
    assert.deepEqual(coords((await overlays())[0]),coords(offset),'one tap outside must commit the edit');
    await selectLine(offset);
    await page.evaluate(()=>tg.toggleSelectedLock());
    await paint(page);
    assert.equal((await drawingState()).selectedLocked,true);
    assert.equal((await drawingState()).pointCount,0);
    await page.evaluate(()=>tg.editPoint(1));
    await paint(page);
    assert.equal((await drawingState()).editingPoint,-1,'locked endpoints cannot be edited');
    await page.evaluate(()=>tg.deselectDrawing());
    await expectClean();
    await start('anyWaves');
    const waveStyle = { color:1, width:4, dashed:true };
    await page.evaluate(s=>tg.setDraftStyle(testChart.getOverlays({groupId:'tg'}).find(o=>o.isDrawing()).id,s),waveStyle);
    for (let i=0;i<3;i++) {await drag(155,350,28, i%2 ? -40 : 40);await page.evaluate(()=>tg.placePoint());}
    await drag(155,350,14,30); await page.evaluate(()=>tg.finishWaves());
    const wave = (await overlays()).find(o=>o.name==='anyWaves');
    assert.equal(wave.points.length,3);
    assert.deepEqual(wave.style,waveStyle);
    await start('brush');
    const brushStyle = { color:3, width:2, dashed:false };
    await page.evaluate(s=>tg.setDraftStyle(testChart.getOverlays({groupId:'tg'}).find(o=>o.isDrawing()).id,s),brushStyle);
    await drag(160,280,60,-90);
    const stroke = (await overlays()).find(o=>o.name==='brush');
    assert.equal(stroke.step,-1);
    assert.deepEqual(stroke.style,brushStyle);
    await f.load(A); await page.evaluate(a=>{tg.setDrawings({...a,drawings:[]});tg.undoDrawing();},A);
    assert.equal((await overlays()).length,0);
  }]),
  ['light first paint and cached theme switches preserve the chart session', async f => {
    const palette = () => f.page.evaluate(() => {
      const styles = testChart.getStyles();
      return {
        mode: document.documentElement.dataset.theme,
        background: getComputedStyle(document.getElementById('chart')).backgroundColor,
        axis: styles.yAxis.tickText.color,
        up: styles.candle.bar.upColor,
        down: styles.candle.bar.downColor,
        draw: styles.overlay.line.color,
        handleBorder: styles.overlay.point.borderColor,
      };
    });
    const light = await palette();
    assert.deepEqual(light, {
      mode: 'light', background: 'rgb(244, 246, 244)', axis: '#424D46', up: '#246A43',
      down: '#AA322C', draw: '#225E86', handleBorder: '#f4f6f4',
    });

    const series = bars(166.77);
    await loadBars(f, { ...A, displayLabel: 'Stock · USDT' }, series);
    const drawingId = await f.page.evaluate(({ symbol, timestamp }) => {
      tg.setCandleType('ohlc');
      tg.setIndicators([{ name: 'VOL', calcParams: [5, 10, 20], pane: 'sub' }]);
      tg.setDrawings({ ...symbol, drawings: [
        { name: 'simpleAnnotation', text: 'Price', points: [{ timestamp, value: 166.77 }] },
      ] });
      return testChart.getOverlays()[0].id;
    }, { symbol: A, timestamp: series[1].timestamp });

    const requestsBefore = await f.requests('getBars');
    await f.page.evaluate(() => tg.setTheme('dark', '#141515'));
    const dark = await palette();
    assert.deepEqual(dark, {
      mode: 'dark', background: 'rgb(20, 21, 21)', axis: '#B0B0B0', up: '#6FA26F',
      down: '#D9655E', draw: '#5BB8F0', handleBorder: '#141515',
    });
    await f.page.evaluate(() => tg.setTheme('light', '#fafbf9'));
    assert.deepEqual(await palette(), { ...light, background: 'rgb(250, 251, 249)', handleBorder: '#fafbf9' });
    assert.deepEqual(await f.requests('getBars'), requestsBefore);
    assert.deepEqual(await f.data(), series);
    assert.deepEqual(await f.page.evaluate(() => {
      const styles = testChart.getStyles();
      const drawing = testChart.getOverlays()[0];
      const arrow = drawing.createPointFigures({ overlay: drawing, coordinates: [{ x: 100, y: 120 }] })
        .find(figure => figure.type === 'polygon');
      return [styles.candle.type, styles.candle.tooltip.title.template, testChart.getIndicators()[0].name,
        drawing.id, arrow.styles.color];
    }), ['ohlc', 'Stock · USDT · 1H', 'VOL', drawingId, light.draw]);
  }, '#light-f4f6f4'],
  ['offline market switch clears the previous market immediately and during retry', async f => {
    await f.load();
    const request = await f.swap(B);
    assert.deepEqual(await f.data(), []);
    await f.fail(request);
    assert.deepEqual(await f.data(), []);
    assert.equal((await f.requests('subscribeBar')).length, 1, 'clearing must not open an intermediate stream');
    await f.page.waitForFunction(() => requests.filter(r => r.action === 'getBars').length === 3);
    await f.fail((await f.requests('getBars')).at(-1), false);
    assert.deepEqual(await f.data(), []);
  }],
  ['offline period switch cannot relabel hourly bars as daily bars', async f => {
    await f.load();
    const request = await f.swap(A, DAY);
    assert.deepEqual(await f.data(), []);
    await f.fail(request);
    assert.deepEqual(await f.data(), []);
  }],
  ['data state exposes when automatic retries are exhausted', async f => {
    let request = await f.swap(A);
    for (const [attempt, wait] of [1000, 2000, 4000, null].entries()) {
      await f.fail(request);
      const state = (await f.requests('dataState')).at(-1).payload;
      assert.equal(state.ready, false);
      assert.equal(state.automaticRetryInMs, wait);
      if (wait !== null) {
        await f.page.waitForFunction(count =>
          requests.filter(r => r.action === 'getBars').length === count, attempt + 2);
        request = (await f.requests('getBars')).at(-1);
      }
    }
    assert.equal((await f.requests('getBars')).length, 4);
  }],
  ['same target keeps its bars while refresh is pending', async f => {
    await f.load();
    const before = await f.data();
    const request = await f.swap({ ...A });
    assert.deepEqual(await f.data(), before);
    await f.fail(request);
    assert.deepEqual(await f.data(), before);
  }],
  ['exchange and native instrument identity are part of the series identity', async f => {
    await f.load();
    await f.swap({ ...A, exchange: 'hyperliquid' });
    assert.deepEqual(await f.data(), []);
    await f.load();
    await f.swap({ ...A, instId: 'replacement_instrument' });
    assert.deepEqual(await f.data(), []);
  }],
  ['late responses after rapid A/B/A swaps cannot repopulate or replace bars', async f => {
    await f.load();
    const oldA = await f.swap(A);
    const oldB = await f.swap(B);
    const currentA = await f.swap(A);
    await f.reply(oldA, { bars: bars(170) });
    await f.reply(oldB, { bars: bars(85545) });
    assert.deepEqual(await f.data(), []);
    await f.reply(currentA, { bars: bars(166.77) });
    assert.equal((await f.data()).at(-1).close, 166.77);
    assert.equal((await f.requests('getBars')).length, 4, 'one init per swap');
  }],
  ['a retry for the abandoned target cannot run after a new target succeeds', async f => {
    await f.load();
    const oldA = await f.swap(A);
    await f.fail(oldA);
    const currentB = await f.swap(B);
    await f.reply(currentB, { bars: bars(85545) });
    await f.page.waitForTimeout(1200); // exceed the first scheduled retry
    assert.equal((await f.requests('getBars')).length, 3);
    assert.equal((await f.data()).at(-1).close, 85545);
  }],
  ['new-target success restores only its drawings and accepts its live bars', async f => {
    await f.load();
    const request = await f.swap(B);
    await f.page.evaluate(({ symbol, timestamp }) => tg.setDrawings({ ...symbol, drawings: [
      { name: 'horizontalStraightLine', points: [{ timestamp, value: 85000 }], lock: false, mode: 'normal' },
    ] }), { symbol: B, timestamp: bars(85545)[0].timestamp });
    assert.deepEqual(await f.data(), []);
    await f.reply(request, { bars: bars(85545) });
    assert.equal((await f.requests('subscribeBar')).length, 2);
    assert.equal(await f.page.evaluate(() => testChart.getOverlays().length), 1);
    await f.page.evaluate(bar => tg.onBar(bar), bars(85546).at(-1));
    assert.equal((await f.data()).at(-1).close, 85546);
  }],
  ['log scale round-trips positive sub-unit prices and labels them positively', async f => {
    await loadBars(f, A, bandBars(0.01, 0.1, 0.025, 0.075));
    await f.page.evaluate(() => tg.setScale('log'));
    await paint(f.page);
    const result = await f.page.evaluate(values => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      return {
        range: axis.getRange(),
        height: axis.getBounding().height,
        ticks: axis.getTicks().map(tick => ({ text: tick.text, value: Number(tick.value) })),
        points: values.map(value => ({
          value,
          pixel: axis.convertToPixel(value),
          roundTrip: axis.convertFromPixel(axis.convertToPixel(value)),
        })),
      };
    }, [0.01, Math.sqrt(0.01 * 0.1), 0.1]);
    assert.ok(result.ticks.length > 0, 'the logarithmic axis should have ticks');
    assert.ok(result.ticks.every(tick => Number.isFinite(tick.value) && tick.value > 0),
      `sub-unit positive prices must not acquire zero/negative labels: ${JSON.stringify(result.ticks)}`);
    for (const point of result.points) {
      near(point.roundTrip, point.value, point.value * 0.03, `log round-trip at ${point.value}`);
    }
    near(result.points[1].pixel, (result.points[0].pixel + result.points[2].pixel) / 2, 2,
      'geometric midpoint below one must be halfway on the log axis');
  }],
  ['log scale stays logarithmic across one', async f => {
    await loadBars(f, A, bandBars(0.1, 10, 0.25, 8));
    await f.page.evaluate(() => tg.setScale('log'));
    await paint(f.page);
    const result = await f.page.evaluate(values => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      return {
        ticks: axis.getTicks().map(tick => ({ text: tick.text, value: Number(tick.value) })),
        points: values.map(value => ({
          value,
          pixel: axis.convertToPixel(value),
          roundTrip: axis.convertFromPixel(axis.convertToPixel(value)),
        })),
      };
    }, [0.1, 1, 10]);
    assert.ok(result.ticks.length > 0);
    assert.ok(result.ticks.every(tick => Number.isFinite(tick.value) && tick.value > 0),
      `positive range crossing one must keep positive ticks: ${JSON.stringify(result.ticks)}`);
    for (const point of result.points) {
      near(point.roundTrip, point.value, point.value * 0.03, `cross-one round-trip at ${point.value}`);
    }
    near(result.points[1].pixel, (result.points[0].pixel + result.points[2].pixel) / 2, 2,
      'one must be halfway between 0.1 and 10 on the log axis');
  }],
  ['flat and tight high-priced bars retain a visible price range on log scale', async f => {
    await loadBars(f, A, bandBars(99999.99, 100000.01, 100000, 100000));
    await f.page.evaluate(() => tg.setScale('log'));
    await paint(f.page);
    const flat = await f.page.evaluate(() => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      return {
        height: axis.getBounding().height,
        low: axis.convertToPixel(99999.99),
        high: axis.convertToPixel(100000.01),
        ticks: axis.getTicks().length,
      };
    });
    assert.ok(flat.ticks > 0, 'flat data still needs a usable price axis');
    assert.ok(flat.low > 0 && flat.low < flat.height && flat.high > 0 && flat.high < flat.height,
      `flat high-priced data must remain inside the plot: ${JSON.stringify(flat)}`);
    assert.ok(Math.abs(flat.high - flat.low) >= 10,
      `the 0.02 price band should not collapse to a sub-pixel at 100,000: ${JSON.stringify(flat)}`);

    await loadBars(f, B, tightHighBars([99999.99, 100000, 100000.01]));
    await paint(f.page);
    const tight = await f.page.evaluate(() => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      return {
        height: axis.getBounding().height,
        low: axis.convertToPixel(99999.98),
        high: axis.convertToPixel(100000.02),
        ticks: axis.getTicks().length,
      };
    });
    assert.ok(tight.ticks > 0);
    assert.ok(tight.low > 0 && tight.low < tight.height && tight.high > 0 && tight.high < tight.height,
      `a tight non-flat high-price range must remain inside the plot: ${JSON.stringify(tight)}`);
    assert.ok(Math.abs(tight.high - tight.low) >= 10,
      `a 0.04 price band around 100,000 should remain visible: ${JSON.stringify(tight)}`);
  }],
  ['log scale falls back to linear for candle ranges containing zero', async f => {
    await loadBars(f, A, bandBars(0, 2, 0.5, 1.5));
    await f.page.evaluate(() => tg.setScale('log'));
    await paint(f.page);
    const zeroRange = await f.page.evaluate(() => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      const range = axis.getRange();
      const middle = (range.from + range.to) / 2;
      return {
        range,
        pixels: [range.from, middle, range.to].map(value => axis.convertToPixel(value)),
        middleValue: axis.convertFromPixel(axis.convertToPixel(middle)),
      };
    });
    expectLinearMapping(zeroRange, 'zero-containing candle range');

    // The chart keeps the selected log mode across a market swap; a negative candle range must
    // take the same safe linear path rather than creating invalid logarithms.
    await loadBars(f, B, bandBars(-2, -1, -1.75, -1.25));
    await paint(f.page);
    const negativeRange = await f.page.evaluate(() => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      const range = axis.getRange();
      const middle = (range.from + range.to) / 2;
      return {
        range,
        pixels: [range.from, middle, range.to].map(value => axis.convertToPixel(value)),
        middleValue: axis.convertFromPixel(axis.convertToPixel(middle)),
      };
    });
    expectLinearMapping(negativeRange, 'negative candle range after market switch');
  }],
  ['a nonpositive main-pane indicator range uses linear mapping', async f => {
    await loadBars(f, A, variedBars([0.1, 1, 0.1, 1, 0.1]));
    await f.page.evaluate(() => {
      tg.setIndicators([{ name: 'BOLL', calcParams: [2, 2], pane: 'main' }]);
      tg.setScale('log');
    });
    await f.page.waitForFunction(() => {
      const indicator = testChart.getIndicators({ id: 'tg_BOLL' })[0];
      return indicator && indicator.result.some(row => Object.values(row).some(value => Number.isFinite(value) && value <= 0));
    }, undefined, { timeout: 3000 });
    await paint(f.page);
    const snapshot = await f.page.evaluate(() => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      const range = axis.getRange();
      const middle = (range.from + range.to) / 2;
      const indicator = testChart.getIndicators({ id: 'tg_BOLL' })[0];
      return {
        range,
        indicatorMinimum: Math.min(...indicator.result.flatMap(row => Object.values(row).filter(Number.isFinite))),
        pixels: [range.from, middle, range.to].map(value => axis.convertToPixel(value)),
        middleValue: axis.convertFromPixel(axis.convertToPixel(middle)),
      };
    });
    assert.ok(snapshot.indicatorMinimum <= 0,
      `fixture must produce a nonpositive BOLL extreme: ${snapshot.indicatorMinimum}`);
    assert.ok(snapshot.range.from <= 0,
      `main-pane indicator extrema must enter the axis range: ${JSON.stringify(snapshot.range)}`);
    expectLinearMapping(snapshot, 'nonpositive main-pane indicator range');
  }],
  ['Auto tracks and resets the price axis while preserving manual Volume and the time frame', async f => {
    await loadBars(f, B, variedBars(Array.from({ length: 60 }, (_, i) => 100 + i)));
    await f.page.evaluate(() => {
      tg.setIndicators([{ name: 'VOL', calcParams: [5, 10, 20], pane: 'sub' }]);
      testChart.setBarSpace(13);
      testChart.scrollByDistance(27);
    });
    await paint(f.page);
    const scaleNotice = () => f.page.evaluate(() => requests.filter(r => r.action === 'scaleState').at(-1)?.payload.automatic);
    const axisState = id => f.page.evaluate(paneId => {
      const axis = testChart.getYAxes({ paneId })[0];
      return { automatic: axis.getAutoCalcTickFlag(), range: axis.getRange() };
    }, id);
    assert.equal(await scaleNotice(), true);
    for (const id of ['tg_sub_VOL', 'candle_pane']) {
      const { x, y, travel } = await f.page.evaluate(id => {
        const r = testChart.getDom(id, 'yAxis').getBoundingClientRect();
        return { x: r.left + r.width / 2, y: r.top + r.height / 4, travel: r.height / 3 };
      }, id);
      await f.page.mouse.move(x, y);
      await f.page.mouse.down();
      await f.page.mouse.move(x, y + travel, { steps: 6 });
      await f.page.mouse.up();
      await paint(f.page);
      assert.equal((await axisState(id)).automatic, false, id);
      assert.equal(await scaleNotice(), id === 'tg_sub_VOL');
    }
    const manualVolume = await axisState('tg_sub_VOL');
    const timeframe = () => f.page.evaluate(() => [
      testChart.getBarSpace().bar, testChart.getOffsetRightDistance(), testChart.getVisibleRange(),
    ]);
    const before = await timeframe();
    await f.page.evaluate(() => tg.resetAutoScale());
    await paint(f.page);
    assert.equal((await axisState('candle_pane')).automatic, true);
    assert.deepEqual(await axisState('tg_sub_VOL'), manualVolume);
    assert.equal(await scaleNotice(), true);
    assert.deepEqual(await timeframe(), before);
  }],
  ['manual y-axis zoom that would cross zero retains the last positive range', async f => {
    await loadBars(f, A, bandBars(0.01, 0.1, 0.025, 0.075));
    await f.page.evaluate(() => tg.setScale('log'));
    await paint(f.page);
    const chartBox = await f.page.locator('#chart').boundingBox();
    const before = await f.page.evaluate(() => {
      const bounds = testChart.getYAxes({ paneId: 'candle_pane' })[0].getBounding();
      return {
        bounds: { left: bounds.left, top: bounds.top, width: bounds.width, height: bounds.height },
        range: testChart.getYAxes({ paneId: 'candle_pane' })[0].getRange(),
      };
    });
    const top = chartBox.y + before.bounds.top;
    const x = chartBox.x + before.bounds.left + before.bounds.width / 2;
    const startY = top + before.bounds.height * 0.2;
    const endY = top + before.bounds.height * 0.8;
    const scaleFactor = endY / startY;
    const wouldBeFrom = before.range.from - (before.range.to - before.range.from) * (scaleFactor - 1) / 2;
    assert.ok(before.range.from > 0 && wouldBeFrom <= 0,
      `the manual drag must attempt to cross zero: before=${JSON.stringify(before.range)}, attemptedFrom=${wouldBeFrom}`);
    await f.page.mouse.move(x, startY);
    await f.page.mouse.down();
    await f.page.mouse.move(x, endY, { steps: 12 });
    await f.page.mouse.up();
    await paint(f.page);
    const after = await f.page.evaluate(() => {
      const axis = testChart.getYAxes({ paneId: 'candle_pane' })[0];
      return axis.getRange();
    });
    assert.ok(Number.isFinite(after.from) && Number.isFinite(after.to) && after.from > 0 && after.to > 0,
      `a rejected zoom must leave a drawable positive range: ${JSON.stringify(after)}`);
    near(after.from, before.range.from, Math.max(Math.abs(before.range.from) * 1e-6, 1e-9),
      'rejected manual zoom keeps the previous lower bound');
    near(after.to, before.range.to, Math.max(Math.abs(before.range.to) * 1e-6, 1e-9),
      'rejected manual zoom keeps the previous upper bound');
  }],
  ['sub-unit drawings save positive prices and survive log/linear switching', async f => {
    const series = bandBars(0.01, 0.1, 0.025, 0.075);
    await loadBars(f, A, series);
    await f.page.evaluate(symbol => tg.setDrawings({ ...symbol, drawings: [] }), A);
    await paint(f.page);
    await f.page.evaluate(() => {
      tg.setMagnet('none');
      tg.setScale('log');
      tg.startDrawing('horizontalStraightLine');
    });
    await paint(f.page);
    const point = await f.page.evaluate(value =>
      testChart.convertToPixel(value, { paneId: 'candle_pane', absolute: true }),
    { timestamp: series[1].timestamp, value: 0.05 });
    const chartBox = await f.page.locator('#chart').boundingBox();
    await f.page.mouse.move(chartBox.x + point.x, chartBox.y + point.y);
    await f.page.mouse.click(chartBox.x + point.x, chartBox.y + point.y);
    await f.page.waitForFunction(() => requests.some(r => r.action === 'drawingsChanged'), undefined, { timeout: 3000 });
    const payload = (await f.requests('drawingsChanged')).at(-1).payload;
    assert.equal(payload.drawings.length, 1);
    assert.equal(payload.drawings[0].points.length, 1);
    near(payload.drawings[0].points[0].value, 0.05, 0.05 * 0.05, 'persisted drawing price');

    for (const mode of ['normal', 'log']) {
      await f.page.evaluate(mode => tg.setScale(mode), mode);
      await paint(f.page);
      const restoredPoints = await f.page.evaluate(() => testChart.getOverlays()
        .filter(overlay => overlay.groupId === 'tg')
        .flatMap(overlay => overlay.points.map(point => point.value)));
      assert.equal(restoredPoints.length, 1);
      assert.ok(restoredPoints.every(value => Number.isFinite(value) && value > 0),
        `drawing anchors must remain positive after switching to ${mode}: ${JSON.stringify(restoredPoints)}`);
    }
  }],
];

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHART_TEST_CHANNEL ? { channel: process.env.CHART_TEST_CHANNEL } : {}) });
  let failed = 0;
  try {
    for (const [name, run, fragment] of tests) {
      const f = await fixture(browser, fragment);
      try { await run(f); console.log(`PASS ${name}`); }
      catch (error) { failed++; console.error(`FAIL ${name}\n${error.stack}`); }
      finally { await f.close(); }
    }
  } finally { await browser.close(); }
  console.log(`${tests.length - failed}/${tests.length} passed (real vendored engine; simulated bridge)`);
  process.exitCode = failed ? 1 : 0;
})().catch(error => { console.error(error); process.exitCode = 1; });
