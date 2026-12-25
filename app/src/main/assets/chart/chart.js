/* TabGreater — KLineChart 10.0.3 host. Plain script, no modules, no build step.
   Kotlin -> JS:  webView.evaluateJavascript("tg.<fn>(<json>)", null)
   JS -> Kotlin:  Native.postMessage(JSON.stringify({id, action, payload}))
   Kotlin -> JS:  replyProxy.postMessage(JSON.stringify({id, result|error}))  -> Native.onmessage
   Live bars:     webView.evaluateJavascript("tg.onBar(<json>)", null)
   Drawings:      tg.setDrawings / startDrawing / cancelDrawing / setMagnet / setDrawingsVisible /
                  removeSelectedDrawing / toggleSelectedLock / deselectDrawing / clearDrawings /
                  setDrawingText / removeDrawing  (Kotlin -> JS, see "drawings" below)
                  Native.postMessage({action:'drawingsChanged'|'drawingState', payload})  (JS -> Kotlin,
                  fire-and-forget notices without an id)

   Loaded after vendor/klinecharts.js and overlays.js (17 drawing templates ported from
   KLineChart Pro; KLineChart itself ships the other 16 the drawing tools use).
   Colours are the app's chart tokens.              */
(function (global) {
  'use strict';

  var K = global.klinecharts;
  var CANDLE_PANE = 'candle_pane';          // klinecharts PaneIdConstants.CANDLE
  var SUB_PANE = 'tg_sub_';                 // our own stable sub-pane ids
  var FAM = 'Roboto, "Helvetica Neue", sans-serif';
  var INIT_LIMIT = 500;
  var PAGE_LIMIT = 1000;
  var RPC_TIMEOUT = 20000;
  var INIT_RETRY_DELAYS = [1000, 2000, 4000];   // three retries for 'init'; see dataLoader.getBars

  var chart = null;
  var generation = 0;                       // bumped on every symbol/period swap
  var nativeHostGeneration = 0;
  var nativeTargetGeneration = 0;
  var loaderMuted = false;                  // true during a batched symbol+period swap
  var clearSeriesOnSwap = false;            // old bars cannot belong to a different target
  var sub = null;                           // { gen: n, callback: fn }
  var candleType = 'candle_solid';
  var marketTitle = '{ticker} · {period}';
  var archiveTitle = null;
  var indexPoints = null, dailyIndex = false, tradingBarSpace = null;
  var indexFit = null;
  var archiveActive = false;

  function candleLegend() {
    if (dailyIndex) { return [{ title: 'Snapshot ', value: '{close}' }]; }
    var labels = [{ title: 'O', value: '{open}' }, { title: 'H', value: '{high}' },
                  { title: 'L', value: '{low}' }, { title: 'C', value: '{close}' }];
    if (indexPoints) {
      var weeklyInput = /w$/.test(indexPoints[0].samples);
      labels.push({ title: '', value: weeklyInput ? '{samples}' : '{samples}d' });
    }
    return labels;
  }

  function archiveLegend(row) {
    var bar = row.current;
    if (!chart.getChartStore().getCrosshair().paneId && !latestInPlot()) { return []; }
    if (!bar.archiveSource) { return candleLegend(); }
    var labels = bar.snapshot ? [{ title: bar.monthlyAverage ? 'Monthly avg ' : 'Snapshot ', value: '{close}' }] : candleLegend();
    if (bar.samples) { labels.push({ title: '', value: '{samples}' }); }
    labels.push({ title: '', value: '{archiveSource}' });
    return labels;
  }

  function latestInPlot() {
    var bars = chart.getDataList();
    if (!bars.length) { return false; }
    var x = chart.getXAxisPane().getXAxisComponent().convertToPixel(bars.length - 1);
    var plot = plotArea();
    return !!plot && x >= 0 && x < plot.width;
  }

  function updateArchiveMarks() {
    var bars = chart.getDataList(), last = bars[bars.length - 1];
    var showLast = !archiveActive || (!!last && !last.archiveSource && latestInPlot());
    var template = archiveActive ? archiveLegend : candleLegend();
    var styles = chart.getStyles();
    if (styles.candle.priceMark.last.show === showLast &&
        styles.candle.tooltip.legend.template === template) { return; }
    chart.setStyles({
      candle: { priceMark: { last: { show: showLast } }, tooltip: { legend: { template: template } } },
      indicator: { tooltip: { showRule: showLast ? 'always' : 'follow_cross' } }
    });
  }

  function archiveChanged() {
    var first = chart.getDataList()[0];
    var wasArchive = archiveActive;
    archiveActive = !!(first && first.archiveSource);
    if (archiveActive || wasArchive) { updateArchiveMarks(); }
    if (archiveActive !== wasArchive) { fitLayout(); }
  }

  function clearArchive() { archiveActive = false; }

  // The range still uses each snapshot's close. Filter the candle widget's draw input only,
  // then paint the snapshot trace with the same axes as the regular candles. The pinned
  // KLineCharts v10 widget has no public hook for omitting individual candles.
  function installArchiveRenderer() {
    var widget = chart.getDrawPaneById(CANDLE_PANE).getMainWidget();
    function filterRows(view, skip) {
      var each = view.eachChildren;
      view.eachChildren = function (draw) {
        if (!archiveActive) { return each.call(this, draw); }
        return each.call(this, function (row, space, i) {
          var bar = row.data.current;
          if (!bar || !bar.archiveSource || !skip(bar)) { draw(row, space, i); }
        });
      };
    }
    filterRows(widget._candleBarView, function (bar) { return bar.snapshot; });
    filterRows(widget._candleAreaView, function () { return true; });
    var drawMain = widget.updateMainContent;
    widget.updateMainContent = function (ctx) {
      drawMain.call(this, ctx);
      if (archiveActive) { drawArchive(ctx, this); }
    };
  }

  function drawArchive(ctx, widget) {
    var rows = chart.getChartStore().getVisibleRangeDataList();
    var xAxis = chart.getXAxisPane().getXAxisComponent();
    var yAxis = widget.getPane().getYAxisComponentById();
    var bounds = widget.getBounding(), source = null, edges = [];
    var halfSpace = chart.getBarSpace().bar / 2;
    var segments = [], points = [];
    rows.forEach(function (row) {
      var bar = row.data.current;
      if (!bar || !bar.archiveSource) { return; }
      var x = row.x;
      if (!source && x + halfSpace > 0 && x - halfSpace < bounds.width) {
        source = bar.archiveSource + (bar.monthlyAverage ? ' monthly avg' : ' archive');
      }
      var next = row.data.next;
      if (next && (next.archiveSource !== bar.archiveSource || next.breakBefore)) {
        edges.push((x + xAxis.convertToPixel(row.dataIndex + 1)) / 2);
      }
      var showPoint = bar.snapshot || candleType === 'area';
      if (points.length && (bar.breakBefore || !showPoint || row.data.prev.archiveSource !== bar.archiveSource)) {
        segments.push(points);
        points = [];
      }
      if (showPoint) { points.push({ x: x, y: yAxis.convertToPixel(bar.close) }); }
    });
    if (points.length) { segments.push(points); }
    if (!source) { return; }
    ctx.save();
    ctx.setLineDash([]);
    ctx.strokeStyle = ctx.fillStyle = theme.axisText;
    ctx.lineWidth = 1.5;
    segments.forEach(function (points) {
      ctx.beginPath();
      if (points.length === 1) {
        ctx.arc(points[0].x, points[0].y, 2, 0, Math.PI * 2);
        ctx.fill();
      } else {
        ctx.moveTo(points[0].x, points[0].y);
        points.slice(1).forEach(function (point) { ctx.lineTo(point.x, point.y); });
        ctx.stroke();
      }
    });
    edges.forEach(function (edge) {
      if (edge <= 0 || edge >= bounds.width) { return; }
      ctx.strokeStyle = theme.crosshair;
      ctx.lineWidth = 1;
      ctx.setLineDash([3, 4]);
      ctx.beginPath();
      ctx.moveTo(edge, 0);
      ctx.lineTo(edge, bounds.height);
      ctx.stroke();
    });
    var label = source;
    ctx.font = '10px ' + FAM;
    var width = ctx.measureText(label).width + 10;
    // Keep the low-price marker readable. On a short pane or manual zoom
    // the source is still available in the chart caption and crosshair.
    if (bounds.width >= width + 12 && bounds.height >= 240 && !rows.some(function (row) {
      return row.data.current && row.x < width + 86 &&
        yAxis.convertToPixel(row.data.current.low) > bounds.height - 35;
    })) {
      ctx.fillStyle = theme.separatorActive;
      ctx.fillRect(6, bounds.height - 21, width, 16);
      ctx.fillStyle = theme.axisText;
      ctx.textBaseline = 'middle';
      ctx.fillText(label, 11, bounds.height - 13);
    }
    ctx.restore();
  }

  /* ------------------------------------------------------------------ RPC */

  var seq = 0, pending = Object.create(null);

  function hasBridge() {
    return typeof global.Native !== 'undefined' &&
           typeof global.Native.postMessage === 'function';
  }

  function rpc(action, payload) {
    return new Promise(function (resolve, reject) {
      if (!hasBridge()) { reject(new Error('no native bridge')); return; }
      var id = 'r' + (++seq);
      pending[id] = {
        resolve: resolve, reject: reject,
        timer: setTimeout(function () {
          delete pending[id];
          var err = new Error('timeout:' + action);
          err.failureKind = 'TRANSIENT';
          err.retryable = true;
          err.retryAfterMs = 0;
          reject(err);
        // The personal archive client allows up to 50 s. Venue calls keep
        // their short deadline so this never changes live price retries.
        }, action === 'getArchive' ? 60000 : RPC_TIMEOUT)
      };
      global.Native.postMessage(JSON.stringify({
        id: id, action: action, payload: payload || {},
        hostGeneration: nativeHostGeneration,
        targetGeneration: nativeTargetGeneration
      }));
    });
  }

  function onNativeMessage(raw) {
    var m; try { m = JSON.parse(raw); } catch (e) { return; }
    if (!m || !m.id) { return; }
    var p = pending[m.id]; if (!p) { return; }
    clearTimeout(p.timer); delete pending[m.id];
    if (m.error) {
      var err = new Error(m.error);
      err.failureKind = m.failureKind || 'TRANSIENT';
      err.retryable = !!m.retryable;
      err.retryAfterMs = Math.max(0, Number(m.retryAfterMs) || 0);
      p.reject(err);
    } else { p.resolve(m.result); }
  }

  if (hasBridge()) { global.Native.onmessage = function (e) { onNativeMessage(e.data); }; }

  function note(kind, text) {
    if (hasBridge()) {
      global.Native.postMessage(JSON.stringify({ action: 'log', payload: { kind: kind, text: String(text) } }));
    }
  }
  global.onerror = function (msg, src, line, col) { note('error', msg + ' @' + line + ':' + col); };

  /* ----------------------------------------------------------- formatting */

  /* Mirrors PriceFormat (core/model): en-US grouping, `.` decimals, no Locale involved. */
  function group(plain) {
    var dot = plain.indexOf('.');
    var integer = dot < 0 ? plain : plain.substring(0, dot);
    var fraction = dot < 0 ? '' : plain.substring(dot);
    if (integer.length <= 3) { return integer + fraction; }
    var out = '', i;
    for (i = 0; i < integer.length; i++) {
      if (i > 0 && (integer.length - i) % 3 === 0) { out += ','; }
      out += integer.charAt(i);
    }
    return out + fraction;
  }

  /* PriceFormat.formatPrice */
  function formatPrice(value, precision) {
    if (!isFinite(value)) { return '—'; }
    var text = Math.abs(value).toFixed(precision);
    var negative = value < 0 && parseFloat(text) !== 0;
    return (negative ? '-' : '') + group(text);
  }

  var COMPACT_UNITS = [[1e12, 'T'], [1e9, 'B'], [1e6, 'M'], [1e3, 'K']];

  /* PriceFormat.formatCompact(value, 2): 31,665.90 · 1.24K · 9.81M · 2.30B · 1.15T */
  function formatCompact(value) {
    if (!isFinite(value)) { return '—'; }
    var magnitude = Math.abs(value), unit = -1, i;
    for (i = 0; i < COMPACT_UNITS.length; i++) {
      if (magnitude >= COMPACT_UNITS[i][0]) { unit = i; break; }
    }
    if (unit < 0) {
      if (Math.abs(parseFloat(value.toFixed(2))) < 1000) { return formatPrice(value, 2); }
      unit = COMPACT_UNITS.length - 1;
    }
    while (true) {
      var scaled = parseFloat((value / COMPACT_UNITS[unit][0]).toFixed(2));
      // 999,999.6 / 1e3 rounds to 1,000.00K: promote to the next unit instead.
      if (Math.abs(scaled) >= 1000 && unit > 0) { unit--; continue; }
      return formatPrice(scaled, 2) + COMPACT_UNITS[unit][1];
    }
  }

  /* --------------------------------------------------------------- theme */

  var DARK_THEME = {
    up:          '#6FA26F',
    down:        '#D9655E',
    volUp:       '#283D29',
    volDown:     '#41211D',
    grid:        '#2C2D2F',
    axisLine:    '#2C2D2F',
    axisText:    '#B0B0B0',
    text:        '#A8ABB2',
    lastTag:     '#73A973',
    crosshair:   '#8B95A5',
    crosshairBg: '#2C2D2F',
    separatorActive: 'rgba(139,149,165,0.12)',
    areaTop:     'rgba(111,162,111,0.01)',
    areaBottom:  'rgba(111,162,111,0.28)',
    areaRipple:  'rgba(111,162,111,0.30)',
    sarUp:       'rgba(45, 192, 142, 0.7)',
    sarDown:     'rgba(249, 40, 85, 0.7)',
    lines: ['#53A8B0', '#FCCD0B', '#FF9E99', '#5856D6', '#FAA426'],
    draw:        '#5BB8F0',                 // user drawings: the palette's sky blue
    drawFill:    'rgba(91,184,240,0.15)',   // the same blue at 15 % for filled shapes
    drawText:    '#FFFFFF',
    drawTextBg:  '#2C2D2F'
  };

  var LIGHT_THEME = {
    up:          '#246A43',
    down:        '#AA322C',
    volUp:       '#477758',
    volDown:     '#AA665D',
    grid:        '#D1D8D2',
    axisLine:    '#A3AEA4',
    axisText:    '#424D46',
    text:        '#19201C',
    lastTag:     '#246A43',
    crosshair:   '#58645D',
    crosshairBg: '#2C3830',
    separatorActive: 'rgba(88,100,93,0.18)',
    areaTop:     'rgba(36,106,67,0.01)',
    areaBottom:  'rgba(36,106,67,0.24)',
    areaRipple:  'rgba(36,106,67,0.30)',
    sarUp:       '#246A43',
    sarDown:     '#AA322C',
    lines: ['#185D72', '#7C5200', '#8F3863', '#473D93', '#955020'],
    draw:        '#225E86',
    drawFill:    'rgba(34,94,134,0.15)',
    drawText:    '#FFFFFF',
    drawTextBg:  '#29465A'
  };

  var root = document.documentElement;
  var theme = root.dataset.theme === 'light' ? LIGHT_THEME : DARK_THEME;

  function setTheme(mode, background) {
    if ((mode !== 'light' && mode !== 'dark') || !/^#[0-9a-f]{6}$/.test(background)) { return; }
    if (root.dataset.theme === mode && root.style.getPropertyValue('--chart-background') === background) { return; }
    root.dataset.theme = mode;
    root.style.setProperty('--chart-background', background);
    theme = mode === 'light' ? LIGHT_THEME : DARK_THEME;
    if (chart !== null) {
      chart.setStyles(buildStyles(theme));
      if (archiveActive) { updateArchiveMarks(); }
      ours().forEach(function (o) { if (o.tgStyle) applyStyle(o, o.tgStyle); });
      fitLayout();
    }
  }

  function buildStyles(t) {
    var background = getComputedStyle(root).getPropertyValue('--chart-background').trim();
    return {
      grid: {
        show: true,
        horizontal: { show: true, size: 1, color: t.grid, style: 'dashed', dashedValue: [2, 2] },
        vertical:   { show: true, size: 1, color: t.grid, style: 'dashed', dashedValue: [2, 2] }
      },
      candle: {
        type: candleType,
        bar: {
          compareRule: 'current_open',
          upColor: t.up,          downColor: t.down,          noChangeColor: t.axisText,
          upBorderColor: t.up,    downBorderColor: t.down,    noChangeBorderColor: t.axisText,
          upWickColor: t.up,      downWickColor: t.down,      noChangeWickColor: t.axisText
        },
        area: {
          lineSize: 2, lineColor: t.up, value: 'close', smooth: false,
          backgroundColor: [
            { offset: 0, color: t.areaTop },
            { offset: 1, color: t.areaBottom }
          ],
          point: { show: false, color: t.up, radius: 4, rippleColor: t.areaRipple, rippleRadius: 8, animation: false, animationDuration: 0 }
        },
        priceMark: {
          show: true,
          // fitLayout also checks the space available above the highest candle.
          high: { show: true, color: t.axisText, textSize: 9, textFamily: FAM, textOffset: 5 },
          low:  { show: true, color: t.axisText, textSize: 9, textFamily: FAM, textOffset: 5 },
          last: {
            show: true, compareRule: dailyIndex ? 'previous_close' : 'current_open',
            upColor: t.lastTag, downColor: t.down, noChangeColor: t.axisText,
            line: { show: true, style: 'dashed', dashedValue: [4, 4], size: 1 },
            text: { show: true, style: 'fill', size: 11, family: FAM, weight: 'normal',
                    color: t === DARK_THEME ? background : '#FFFFFF', borderRadius: 2, borderSize: 0, borderColor: 'transparent',
                    paddingLeft: 4, paddingRight: 4, paddingTop: 3, paddingBottom: 3 }
          }
        },
        tooltip: {
          showRule: 'always', showType: 'standard',
          offsetLeft: 8, offsetTop: 6, offsetRight: 8, offsetBottom: 6,
          title:  { show: true, size: 11, family: FAM, weight: 'normal', color: t.axisText,
                    marginLeft: 8, marginTop: 6, marginRight: 8, marginBottom: 2,
                     template: marketTitle },
          // 10 px with tight margins so O/H/L/C still fits on ONE row at 360 dp with six-figure
          // prices — drawStandardTooltipLegends wraps to a second row as soon as it does not.
          legend: { size: 10, family: FAM, weight: 'normal', color: t.text,
                    marginLeft: 6, marginTop: 2, marginRight: 3, marginBottom: 2,
                    defaultValue: '—',
                    template: candleLegend() },
          features: []
        }
      },
      indicator: {
        ohlc: { compareRule: 'current_open', upColor: t.volUp, downColor: t.volDown, noChangeColor: t.axisText },
        bars: [ { style: 'fill', borderStyle: 'solid', borderSize: 1, borderDashedValue: [2, 2],
                  upColor: t.volUp, downColor: t.volDown, noChangeColor: t.axisText } ],
        circles: [ { style: 'fill', borderStyle: 'solid', borderSize: 1, borderDashedValue: [2, 2],
                      upColor: t.sarUp, downColor: t.sarDown, noChangeColor: '#76808F' } ],
        lines: t.lines.map(function (c) {
          return { style: 'solid', smooth: false, size: 1, dashedValue: [2, 2], color: c };
        }),
        lastValueMark: { show: false, text: { show: false } },
        tooltip: {
          showRule: 'always', showType: 'standard',
          title:  { show: true, showName: true, showParams: true,
                    size: 11, family: FAM, weight: 'normal', color: t.axisText,
                    marginLeft: 8, marginTop: 4, marginRight: 8, marginBottom: 2 },
          legend: { size: 11, family: FAM, weight: 'normal', color: t.text,
                    marginLeft: 8, marginTop: 2, marginRight: 8, marginBottom: 2, defaultValue: '—' },
          features: []
        }
      },
      xAxis: {
        show: true, size: 'auto',
        axisLine: { show: true, size: 1, color: t.axisLine },
        tickLine: { show: false, size: 1, length: 3, color: t.axisLine },
        tickText: { show: true, color: t.axisText, size: 10, family: FAM, weight: 'normal',
                    marginStart: 4, marginEnd: 4 }
      },
      yAxis: {
        show: true, size: 'auto',
        axisLine: { show: true, size: 1, color: t.axisLine },
        tickLine: { show: false, size: 1, length: 3, color: t.axisLine },
        tickText: { show: true, color: t.axisText, size: 10, family: FAM, weight: 'normal',
                    marginStart: 6, marginEnd: 6 }
      },
      separator: { size: 1, color: t.axisLine, fill: true, activeBackgroundColor: t.separatorActive },
      crosshair: {
        show: true,
        horizontal: {
          show: true,
          line: { show: true, style: 'dashed', dashedValue: [4, 2], size: 1, color: t.crosshair },
          text: { show: true, style: 'fill', color: '#FFFFFF', size: 11, family: FAM, weight: 'normal',
                  borderStyle: 'solid', borderSize: 0, borderColor: t.crosshairBg, borderRadius: 2,
                  backgroundColor: t.crosshairBg,
                  paddingLeft: 4, paddingRight: 4, paddingTop: 3, paddingBottom: 3 },
          features: []
        },
        vertical: {
          show: true,
          line: { show: true, style: 'dashed', dashedValue: [4, 2], size: 1, color: t.crosshair },
          text: { show: true, style: 'fill', color: '#FFFFFF', size: 11, family: FAM, weight: 'normal',
                  borderStyle: 'solid', borderSize: 0, borderColor: t.crosshairBg, borderRadius: 2,
                  backgroundColor: t.crosshairBg,
                  paddingLeft: 4, paddingRight: 4, paddingTop: 3, paddingBottom: 3 }
        }
      },
      /* Every key of the v10 OverlayStyle default (getDefaultOverlayStyle, vendor/klinecharts.js
         11746–11819: point 11769, line 11779, rect 11786, polygon 11795, circle 11803, arc 11811,
         text 11749/11817), with the active chart palette. OverlayView.drawFigures (8949) merges
         these under each template's own `styles` and each figure's `styles` (8960), so a
         template only has to name what differs (e.g. style: 'dashed' / 'stroke_fill').
         Point handles (drawDefaultFigures 8991) double as touch targets: radius + border = 8 px. */
      overlay: {
        point: {
          color: t.draw, borderColor: background, borderSize: 2, radius: 6,
          activeColor: t.draw, activeBorderColor: background, activeBorderSize: 2, activeRadius: 6
        },
        line:    { style: 'solid', smooth: false, color: t.draw, size: 1, dashedValue: [4, 3] },
        rect:    { style: 'fill', color: t.drawFill, borderColor: t.draw, borderSize: 1, borderRadius: 0,
                   borderStyle: 'solid', borderDashedValue: [4, 3] },
        polygon: { style: 'fill', color: t.drawFill, borderColor: t.draw, borderSize: 1,
                   borderStyle: 'solid', borderDashedValue: [4, 3] },
        circle:  { style: 'fill', color: t.drawFill, borderColor: t.draw, borderSize: 1,
                   borderStyle: 'solid', borderDashedValue: [4, 3] },
        arc:     { style: 'solid', color: t.draw, size: 1, dashedValue: [4, 3] },
        text:    { style: 'fill', color: t.drawText, size: 11, family: FAM, weight: 'normal',
                   borderStyle: 'solid', borderDashedValue: [2, 2], borderSize: 0, borderRadius: 2,
                   borderColor: t.drawTextBg, backgroundColor: t.drawTextBg,
                   paddingLeft: 4, paddingRight: 4, paddingTop: 3, paddingBottom: 3 }
      }
    };
  }

  /* --------------------------------------------------------- data loader */

  // Jump in pages on long periods. On intraday charts a jump reaches the beginning of
  // the current buffer, and the normal left-edge loader brings in the preceding page.
  // Never spool years of minute bars in response to a single tap.
  var seek = 0, pageBusy = false, olderAvailable = false, pageFailed = false;
  var datedWindow = null, earlierEnd = null;
  var extendHistory = false, archiveInfo = null, archiveFailed = false, archiveOnly = false;
  var probeBudget = 0, archiveNext = false, archivePreview = false;
  function reportHistory() {
    var rows = chart && chart.getDataList();
    if (!rows || !rows.length) return;
    var status = {
      first: rows[0].timestamp, last: rows[rows.length-1].timestamp, count: rows.length,
      more: olderAvailable, loading: pageBusy || seek > 0, failed: pageFailed, earlierEnd: earlierEnd
    };
    if (extendHistory) Object.assign(status, {
      archiveStart: archiveInfo && archiveInfo.start, archiveEnd: archiveInfo && archiveInfo.through,
      earlierSource: archiveInfo && archiveInfo.earlierSource, earlierThrough: archiveInfo && archiveInfo.earlierThrough,
      monthlyThrough: archiveInfo && archiveInfo.monthlyThrough, archivePartial: !!(archiveInfo && archiveInfo.partial),
      venueStart: archiveInfo && archiveInfo.venueStart,
      archiveRelease: archiveInfo && archiveInfo.release, archiveStale: !!(archiveInfo && archiveInfo.stale),
      archiveFailed: archiveFailed, venueFailure: archiveInfo && archiveInfo.venueFailure,
      venueRetryAt: archiveInfo && archiveInfo.venueRetryAt
    });
    notice('historyState', status);
  }
  function stopSeek() {
    if (seek) { seek = 0; reportHistory(); }
  }
  ['touchstart','mousedown','wheel'].forEach(function (name) {
    window.addEventListener(name, stopSeek, {capture:true, passive:true});
  });
  function goEarlier() {
    if (!seek || !chart || pageBusy) return;
    var n = chart.getDataList().length, area = plotArea();
    if (!n || !area) { stopSeek(); return; }
    var right = Math.max(0, Math.floor(area.width / chart.getBarSpace().bar) - 2);
    seek--;
    if (!olderAvailable) seek = 0;
    // scrollToDataIndex aligns the requested bar with the right edge.
    if (n <= right && !olderAvailable) chart.scrollToRealTime();
    else chart.scrollToDataIndex(Math.min(n - 1, right));
    if (!pageBusy) seek = 0;
    reportHistory();
  }
  function navigateHistory(earlier) {
    if (!chart || progress() || input.editingPoint() >= 0) return;
    input.stopFling();
    deselect(); stateSoon();
    tg.resetAutoScale();
    seek = 0;
    if (!earlier) {
      chart.scrollToRealTime();
      reportHistory();
      return;
    }
    // A finite burst also bounds the cost of listings with long runs of sparse pages.
    seek = ['day','week','month'].indexOf(chart.getPeriod().type) >= 0 ? 12 : 1;
    goEarlier();
  }

  // Ask the venue first. Never send a reference timestamp back to the exchange.
  // This is a separate RPC so a slow archive cannot consume the live request budget.
  function extendPage(params, gen, page, failure) {
    var before = page.bars.length ? page.bars[0].timestamp : (params.timestamp || null);
    return rpc('getArchive', {before:before}).then(function (data) {
      if (gen !== generation) return null;
      if (!data || !data.points || !data.points.length) {
        return null;
      }
      var gaps = new Set(data.breaks || []);
      var prefix = data.points.map(function (p) {
        var monthly = !!data.monthlySource && data.monthlyThrough != null && p.timestamp <= data.monthlyThrough;
        var earlier = !!data.earlierSource && data.earlierThrough != null && p.timestamp <= data.earlierThrough;
        var bar = {timestamp:p.timestamp, close:p.close, monthlyAverage:monthly,
          archiveSource:monthly ? data.monthlySource : earlier ? data.earlierSource : data.source,
          snapshot:p.open == null, breakBefore:gaps.has(p.timestamp)};
        bar.open = bar.snapshot ? p.close : p.open;
        bar.high = bar.snapshot ? p.close : p.high;
        bar.low = bar.snapshot ? p.close : p.low;
        if (p.samples) bar.samples = /w$/.test(p.samples) ? p.samples : p.samples + 'd';
        return bar;
      });
      if (before && prefix[prefix.length - 1].timestamp >= before) throw new Error('Overlapping archive');
      archiveOnly = before == null;
      if (archiveOnly && archiveTitle) {
        marketTitle = archiveTitle;
        chart.setStyles({candle:{tooltip:{title:{template:marketTitle}}}});
      }
      archiveInfo = {start:data.start, through:data.through, venueStart:before, stale:data.stale || false,
        earlierSource:data.earlierSource || null, earlierThrough:data.earlierThrough == null ? null : data.earlierThrough,
        monthlyThrough:data.monthlyThrough == null ? null : data.monthlyThrough, partial:!!data.partial,
        release:data.release || null, venueFailure:failure ? failure.failureKind : null,
        venueRetryAt:failure && failure.retryable && failure.retryAfterMs > 0 &&
          (failure.failureKind === 'RATE_LIMITED' || failure.failureKind === 'DEFERRED') ?
          Date.now() + failure.retryAfterMs : null};
      return {bars:prefix.concat(page.bars), hasMoreOlder:false};
    })['catch'](function (err) {
      if (gen === generation) {
        archiveFailed = true;
        note('warn', 'Earlier history unavailable: ' + err.message);
      }
      return null;
    });
  }

  function deliverPage(params, gen, res) {
    if (gen !== generation) return;
    pageBusy = false; pageFailed = false;
    olderAvailable = !!(res && res.hasMoreOlder && res.bars && res.bars.length);
    earlierEnd = (res && res.earlierEnd) || null;
    params.callback((res && res.bars) || [], {forward:olderAvailable, backward:false});
    archiveChanged();
    reportHistory();
    if (seek) requestAnimationFrame(function () { if (gen === generation) goEarlier(); });
    if (params.type === 'init') {
      notice('dataState', {ready:true});
      if (res && res.bars && res.bars.length) barsDelivered(gen);
    }
    // Thin listings need a boundary check even if they already fill the viewport.
    // Limit automatic paging. Long venue histories page normally on a drag / Go to start.
    if (extendHistory && olderAvailable && !pageBusy && !seek && (archiveNext ||
        (probeBudget > 0 &&
         res.bars.length < (params.type === 'init' ? INIT_LIMIT : PAGE_LIMIT)))) {
      probeBudget--;
      var first = chart.getDataList()[0];
      requestAnimationFrame(function () {
        if (gen !== generation || pageBusy || seek || !olderAvailable || chart.getDataList()[0] !== first) return;
        var store = chart.getChartStore();
        if (typeof store._processDataLoad === 'function') store._processDataLoad('forward');
      });
    }
  }

  /* One attempt of a getBars round.
     - 'init'      : retried with backoff, because klinecharts clears _dataList on an empty init
                     reply and nothing else would ever ask again.
     - 'forward'   : keep retryable failures pageable on the next drag to the left edge.
                     That is loop-safe — _addData skips _adjustVisibleRange for an empty array.
     Every path ends in exactly one params.callback(), or the store stays _loading forever. */
  function requestBars(params, gen, attempt) {
    // Native owns the blocked interval and its deadline. A temporary daily view must
    // neither request 1D from the venue nor race that interval when the wait ends.
    if (archivePreview && params.type === 'init') {
      return extendPage(params, gen, {bars:[]}).then(function (page) {
        if (page) deliverPage(params, gen, page);
        else failed({message:'Daily archive unavailable', failureKind:'TRANSIENT', retryable:false});
      });
    }
    if (params.type === 'forward') {
      pageBusy = true; pageFailed = false; reportHistory();
      if (archiveNext) {
        archiveNext = false;
        var empty = {bars:[], hasMoreOlder:false};
        extendPage(params, gen, empty).then(function (page) { deliverPage(params, gen, page || empty); });
        return;
      }
    }
    rpc('getBars', {
      exchange:  params.symbol.exchange,
      ticker:    params.symbol.ticker,
      instId:    params.symbol.instId,           // venue-native id, e.g. "BTCUSDT" / "XXBTZEUR"
      type:      params.type,                    // 'init' | 'forward' (older) | 'backward' (newer)
      timestamp: params.timestamp,               // ms; null on 'init'
      span:      params.period.span,
      unit:      params.period.type,             // 'minute'|'hour'|'day'|'week'|'month'
      limit:     params.type === 'init' ? INIT_LIMIT : PAGE_LIMIT
    }).then(function (res) {
      if (gen !== generation) { return; }        // stale: symbol/period changed mid-flight
      if (extendHistory && res && !res.hasMoreOlder && !res.earlierEnd) {
        if (params.type === 'init' && res.bars.length) {
          // Show and subscribe to the live market first, even when the file host is slow.
          archiveNext = true;
          deliverPage(params, gen, {bars:res.bars, hasMoreOlder:true});
          return;
        }
        return extendPage(params, gen, res).then(function (extended) {
          deliverPage(params, gen, extended || res);
        });
      }
      deliverPage(params, gen, res);
    }, function (err) {
      if (gen !== generation) return;
      if (extendHistory && attempt === 0 &&
          ['MARKET_PAUSED','TRANSIENT','RATE_LIMITED','DEFERRED'].indexOf(err.failureKind) >= 0) {
        return extendPage(params, gen, {bars:[]}, err).then(function (page) {
          if (page) deliverPage(params, gen, page);
          else failed(err);
        });
      }
      failed(err);
    });
    function failed(err) {
      if (gen !== generation) { return; }
      note('warn', 'getBars ' + params.type + ' try ' + (attempt + 1) + ': ' + err.message);
      var wait = params.type === 'init' && err.retryable && attempt < INIT_RETRY_DELAYS.length ?
        Math.max(INIT_RETRY_DELAYS[attempt], err.retryAfterMs || 0) : null;
      if (params.type === 'init') {
        // Distinguish the scheduled retry from a provider deadline after the last attempt.
        notice('dataState', {
          ready: false,
          error: String(err.message || 'Chart data is unavailable.'),
          failureKind: err.failureKind || 'TRANSIENT',
          retryable: !!err.retryable,
          retryAfterMs: err.retryAfterMs || 0,
          automaticRetryInMs: wait
        });
      }
      if (wait !== null) {
        setTimeout(function () {
          if (gen !== generation) { return; }    // a newer swap owns the store now
          requestBars(params, gen, attempt + 1);
        }, wait);
        return;                                  // still loading: the callback comes with the retry
      }
      if (params.type === 'init') {
        note('error', 'getBars init gave up after ' + (attempt + 1) + ' tries');
        params.callback([], false);
      } else {
        seek = 0; pageBusy = false; pageFailed = true; olderAvailable = !!err.retryable;
        params.callback([], { forward: olderAvailable, backward: false });
        reportHistory();
      }
    }
  }

  var dataLoader = {
    // params: { type:'init'|'forward'|'backward', timestamp:number|null, symbol, period, callback }
    getBars: function (params) {
      if (loaderMuted) {
        // resetData/setPeriod do NOT clear KLineChart's series until an init callback.
        // Clear synchronously before publishing a different symbol/period, even if the real
        // request fails or waits through a long retry. Keep same-target bars during refresh.
        if (clearSeriesOnSwap && params.type === 'init') { params.callback([], false); }
        return;
      }
      if (indexPoints) {
        if (params.type !== 'init') { params.callback([], false); return; }
        // Even the area renderer needs bounds for its price axis and drawing magnets.
        // Each daily point has just one snap level, and the tooltip only reports that value.
        var points = dailyIndex ? indexPoints.map(function (p) {
          return { timestamp: p.timestamp, close: p.close, open: p.close, high: p.close, low: p.close };
        }) : indexPoints;
        params.callback(points, false);
        reportHistory();
        barsDelivered(generation);
        notice('dataState', { ready: true });
        return;
      }
      if (datedWindow && params.type === 'init') {
        // The native date picker verified this day before switching. Do not fetch it twice,
        // subscribe to live bars, or join across a missing interval.
        olderAvailable = !!datedWindow.hasMoreOlder;
        params.callback(datedWindow.bars.slice(), {forward: olderAvailable, backward: false});
        reportHistory();
        barsDelivered(generation);
        notice('dataState', {ready: true});
        return;
      }
      if (params.type === 'backward') { params.callback([], false); return; }
      requestBars(params, generation, 0);
    },

    subscribeBar: function (params) {
      if (loaderMuted || indexPoints || datedWindow || archiveOnly) { return; }
      sub = { gen: generation, callback: params.callback };
      rpc('subscribeBar', {
        exchange: params.symbol.exchange,
        ticker:   params.symbol.ticker,
        instId:   params.symbol.instId,
        span:     params.period.span,
        unit:     params.period.type
      })['catch'](function (e) { note('warn', 'subscribeBar: ' + e.message); });
    },

    unsubscribeBar: function () {
      if (!sub) { return; }
      sub = null;
      rpc('unsubscribeBar', {})['catch'](function () {});
    }
  };

  /* --------------------------------------------------------- indicators */

  /* KLineChart paints a built-in indicator's legend in the FIGURE's colour: getIndicatorTooltipData
     feeds `figure.styles().color` into both the title and the value row, so VOLUME reads in the
     dark volume green (#283D29) and MACD in the bar red (#41211D) — near-black on #141515.
     `indicator.tooltip.legend.color` is only honoured on the OTHER branch of that function, the one
     taken when the indicator carries a `createTooltipDataSource`. So sub-pane indicators get one.
     Main-pane indicators (MA, BOLL, …) keep the engine's per-line colours on purpose: those are the
     bright line colours and they are what identifies the line. */
  function greyLegend(params) {
    var ind = params.indicator;
    var result = ind.result || [];
    var idx = params.crosshair.dataIndex;
    if (idx === undefined || idx === null) { idx = result.length - 1; }
    var row = result[idx] || {};
    var calcParams = ind.calcParams || [];
    var legends = [];
    (ind.figures || []).forEach(function (fig) {
      if (!fig.title) { return; }
      var v = row[fig.key];
      var text = '—';
      if (typeof v === 'number' && isFinite(v)) {
        text = ind.id === oiId ? formatInterest(v, 3) :
          (ind.shouldFormatBigNumber ? formatCompact(v) : formatPrice(v, ind.precision));
      }
      legends.push({ title: { text: fig.title, color: theme.text }, value: { text: text, color: theme.text } });
    });
    return {
      name: ind.id === oiId ? '' : ind.shortName,
      calcParamsText: calcParams.length > 0 ? '(' + calcParams.join(',') + ')' : '',
      legends: legends,
      features: []
    };
  }

  // The built-in renderer joins lines only after two segments exist. Show the first real
  // result as a dot, or the first two as one segment, without extending them into earlier bars.
  function drawShortSeries(params) {
    var ind = params.indicator, result = ind.result || [], last = result.length - 1;
    if (last < 0) return false;
    var ctx = params.ctx, x = params.xAxis.convertToPixel(last), line = 0;
    ind.figures.forEach(function (fig) {
      if (fig.type !== 'line') return;
      var color = theme.lines[line++ % theme.lines.length], key = fig.key;
      var v = result[last][key], previous = (result[last - 1] || {})[key];
      if (!num(v) || num((result[last - 2] || {})[key])) return;
      var y = params.yAxis.convertToPixel(v);
      ctx.beginPath();
      if (num(previous)) {
        ctx.strokeStyle = color;
        ctx.moveTo(params.xAxis.convertToPixel(last - 1), params.yAxis.convertToPixel(previous));
        ctx.lineTo(x, y);
        ctx.stroke();
      } else {
        ctx.fillStyle = color;
        ctx.arc(x, y, 2.5, 0, Math.PI * 2);
        ctx.fill();
      }
    });
    return false;
  }

  // Keep sampled indicator legends compact on a phone. An empty field while scrubbing an early
  // bar means that the calculation had not warmed up yet, not a measured zero.
  function indexLegend(params) {
    var ind = params.indicator, values = ind.result || [], i = params.crosshair.dataIndex;
    var row = values[num(i) ? i : values.length - 1] || {};
    var main = ind.paneId === CANDLE_PANE;
    var name = ind.name, period = ind.calcParams, width = params.bounding.width;
    var compact = width < 310 || ind.figures.length >= 4;
    var legends = [], line = 0;
    var title = ['BOLL', 'KDJ', 'DMI'].indexOf(name) >= 0 ? name : '';
    if (main && params.bounding.height < 210) {
      var overlays = chart.getIndicators({paneId: CANDLE_PANE});
      if (overlays.length >= 3 && !params.crosshair.paneId) {
        return { name: ind.id === overlays[0].id ? overlays.map(function (o) { return o.name; }).join(' · ') : '',
          calcParamsText: '', legends: [], features: [] };
      }
    }
    ind.figures.forEach(function (fig, index) {
      var key = fig.key, v = row[key];
      var color = fig.type === 'line' ? theme.lines[line++ % theme.lines.length] : theme.text;
      var label = name === 'RSI' ? 'RSI' + period[index] : key.toUpperCase();
      if (name === 'MA' || name === 'EMA') label = name + period[index];
      if (name === 'DMI') label = {pdi:'+DI', mdi:'-DI', adx:'ADX', adxr:'ADXR'}[key] || label;
      var digits = main ? ind.precision : (name === 'MACD' && Math.abs(v) < 1 ? 4 : 2);
      var text = num(v) ? formatPrice(v, digits) : '—';
      legends.push({ title: {text: label + ' ', color: color}, value: {text: text, color: color} });
    });
    // At very small pane heights, keep the trace visible. Tap/hold for a numeric readout.
    if (!main && !params.crosshair.paneId && params.bounding.height < 30) {
      title = name;
      legends = [];
    } else if (compact && name === 'DMI') {
      title = '';
    }
    return { name: title, calcParamsText: '', legends: legends, features: [] };
  }

  // Run the vendor formula independently for each source and skip bars without its inputs.
  function archiveIndicatorCalc(calc, name) {
    var needsVolume = name === 'VOL' || name === 'OBV';
    var needsRange = ['SAR', 'KDJ', 'CCI', 'DMI'].indexOf(name) >= 0;
    function usable(bar) {
      if (needsVolume) { return !bar.archiveSource && num(bar.volume); }
      return !needsRange || !bar.snapshot;
    }
    return function (bars, indicator) {
      if (!bars.length || !bars[0].archiveSource) { return calc(bars, indicator); }
      var result = [];
      for (var start = 0; start < bars.length;) {
        var first = bars[start];
        if (!usable(first)) {
          result[start++] = {};
          continue;
        }
        var end = start + 1;
        while (end < bars.length && bars[end].archiveSource === first.archiveSource &&
               !bars[end].breakBefore && usable(bars[end])) { end++; }
        var values = calc(bars.slice(start, end), indicator);
        for (var i = 0; i < values.length; i++) { result[start + i] = values[i]; }
        start = end;
      }
      return result;
    };
  }

  // spec item: { name:'MA', calcParams:[5,10,30], pane:'main'|'sub', height?:number }
  function applyIndicators(spec) {
    if (chart === null) { return; }
    spec = spec || [];
    var wanted = Object.create(null), i, s, id;
    for (i = 0; i < spec.length; i++) {
      s = spec[i];
      if (indexPoints && (s.name === 'VOL' || s.name === 'OBV')) { continue; }
      if (dailyIndex && ['MA', 'EMA', 'BOLL', 'MACD', 'RSI'].indexOf(s.name) < 0) { continue; }
      wanted['tg_' + s.name] = s;
    }
    // remove what is no longer wanted
    var live = chart.getIndicators();
    for (i = 0; i < live.length; i++) {
      if (live[i].id.indexOf('tg_') === 0 && !wanted[live[i].id]) {
        chart.removeIndicator({ id: live[i].id });
      }
    }
    // create / update the rest
    for (id in wanted) {
      s = wanted[id];
      var paneId = (s.pane === 'main') ? CANDLE_PANE : (SUB_PANE + s.name);
      var existing = chart.getIndicators({ id: id });
      if (existing.length === 0) {
        chart.createIndicator({
          id: id, name: s.name, paneId: paneId,
          calcParams: s.calcParams || undefined,
          draw: indexPoints ? drawShortSeries : null,
          createTooltipDataSource: indexPoints ? indexLegend : ((s.pane === 'main') ? undefined : greyLegend)
        }, s.pane === 'main');  // stack on the price pane; replacing it loses earlier selections
        var created = chart.getIndicators({ id: id })[0];
        if (created && !indexPoints) {
          chart.overrideIndicator({ id: id, calc: archiveIndicatorCalc(created.calc, s.name) });
        }
        if (s.name === 'SAR') {
          // A monthly bar can be 40 px wide. Keep SAR dots from covering its whole body.
          var sar = chart.getIndicators({id:id})[0];
          if (sar) chart.overrideIndicator({id:id, figures:sar.figures.map(function (fig) {
            return Object.assign({}, fig, {attrs:function (p) {
              return {r:Math.max(1, Math.min(3, p.barSpace.halfGapBar))};
            }});
          })});
        } else if (s.name === 'EMA' || s.name === 'BOLL') {
          // Different line patterns distinguish overlapping averages and bands in either theme.
          var indicator = chart.getIndicators({id:id})[0];
          if (indicator) chart.overrideIndicator({id:id, figures:indicator.figures.map(function (fig) {
            return Object.assign({}, fig, { styles: function (p) {
              return {style:'dashed', dashedValue:p.indicator.name === 'EMA' ? [4, 2] : [1, 2]};
            } });
          })});
        }
        if (s.pane !== 'main') {
          chart.setPaneOptions({ id: paneId, height: s.height || 90, minHeight: 40, dragEnabled: true });
        }
      } else if (s.calcParams && existing[0].calcParams.join(',') !== s.calcParams.join(',')) {
        chart.overrideIndicator({ id: id, calcParams: s.calcParams });
      }
    }
  }

  // Open interest is an independent sampled series, never candle volume. Match samples
  // to the visible bars, leaving unsupported history and outages blank.
  var oiId = 'futures_oi', oiPane = 'futures_interest';
  // Two-decimal volume notation can label several OI ticks identically (e.g. 2.20K).
  // Keep small quantities unscaled and retain the precision of the engine's tick interval.
  function formatInterest(value, digits) {
    var unit = Math.abs(value) < 10000 ? null : COMPACT_UNITS.find(function (u) {
      return Math.abs(value) >= u[0];
    });
    var scaled = unit ? value / unit[0] : value;
    var places = digits === undefined ? 0 : digits;
    if (digits === undefined) {
      while (places < 9 && Math.abs(+scaled.toFixed(places) - scaled) > 1e-10) places++;
    }
    return formatPrice(scaled, places) + (unit ? unit[1] : '');
  }
  K.registerYAxis({ name: 'tg_interest', createTicks: function (params) {
    return params.defaultTicks.map(function (t) {
      return { value: t.value, coord: t.coord, text: formatInterest(+t.value) };
    });
  } });
  K.registerIndicator({ name: 'TG_OI', shortName: 'OI', precision: 3, shouldFormatBigNumber: true,
    figures: [{ key: 'oi', title: 'OI: ', type: 'line' }], calc: function () { return []; } });
  function setInterest(samples, interval) {
    if (!chart) return;
    var exists = chart.getIndicators({id:oiId}).length > 0;
    if (!samples.length) {
      if (exists) { chart.removeIndicator({ id: oiId }); fitLayout(); }
      return;
    }
    function calculate(bars) {
      var index = -1;
      return bars.map(function (bar,i) {
        var end = bar.timestamp + interval;
        if (interval === 30 * 86400000) {
          var start = new Date(bar.timestamp);
          end = Date.UTC(start.getUTCFullYear(), start.getUTCMonth()+1, 1);
        }
        if (i+1 < bars.length) end = Math.min(bars[i+1].timestamp, end);
        while (index+1 < samples.length && samples[index+1][0] < end) index++;
        if (index < 0 || samples[index][0] < bar.timestamp - Math.max(0, 300000-interval)) return {};
        return { oi: samples[index][1] };
      });
    }
    if (exists) chart.overrideIndicator({ id: oiId, calc: calculate });
    else {
      chart.createIndicator({ id: oiId, name: 'TG_OI', paneId: oiPane, calc: calculate,
        createTooltipDataSource: greyLegend }, false);
      chart.overrideYAxis({ paneId: oiPane, name: 'tg_interest' });
      fitLayout();
    }
    setTimeout(stateSoon, 50);
  }

  /* ------------------------------------------------------------- drawings */

  /* How touch drives an overlay in KLineChart 10.0.3 (line numbers in vendor/klinecharts.js):
     - touchstart: EventHandlerImp (1760-1790) -> Event.touchStartEvent (2650), which dispatches
       'mouseDownEvent' into the main widget (2661). OverlayView's own mouseDownEvent (8579) only
       consumes it to start a continuous overlay (brush: startContinuousDrawing, 8588); on a
       finished overlay the hit figure consumes it (_figureMouseDownEvent 8733 ->
       setPressedOverlayInfo). Not consumed -> the chart starts scrolling (2691).
     - touchmove, once past 5 px (ManhattanDistance.CancelTap 1381, checked at 1614):
       Event.touchMoveEvent (2720) -> 'pressedMouseMoveEvent' (2729) -> OverlayView (8623). A brush
       adds a point (8631); a pressed overlay moves, a point handle through eventPressedPointMove
       (8643 -> OverlayImp 8391), the body through eventPressedOtherMove (8646 -> 8414). Not
       consumed -> scroll, or the crosshair drag after a long press.
     - touchend: Event.touchEndEvent (2755) -> 'mouseUpEvent' (2763) -> OverlayView (8595): a brush
       completes (8602-8604, onDrawEnd), a pressed overlay gets onPressedMoveEnd (8611).
     - drawing-input.js captures step tools and enlarged point handles before the vendor recognizer.
       It drives the same widget directly, preserving snapping without a 500 ms double-tap delay.
     - a native tap (no move, no long press): _touchEndHandler -> tapEvent (1697) -> Event.tapEvent (2803)
       -> 'mouseClickEvent' (2808) -> OverlayView (8507). A step-mode overlay in progress takes
       the tap as its next point (stepDrawingModeEventMoveForDrawing 8519, nextStep 8521) and
       finishes on the last one (progressOverlayComplete 8523, onDrawEnd 8524); that same tap then
       click-selects it (8527 -> setClickOverlayInfo 14543 -> onSelected). With nothing in
       progress a hit figure selects its overlay (_figureMouseClickEvent 8751) and a tap on empty
       chart deselects (8533).
     - a second tap within 500 ms and 30 px is a double tap (1690; Delay 1374, ManhattanDistance
       1379) -> mouseDoubleClickEvent (8542) -> forceComplete (8549). That is how anyWaves ends on
       a phone, and why a drawing finished with too few points is discarded (finished()).
     - while an overlay is in progress OverlayView.dispatchEvent (8890) handles every event
       itself, without hit-testing figures. The precision cursor sends mouseMoveEvent for live previews.
     Figure hit tests are +-2 px (DEVIATION 5163; lines 5218, arcs 5435); polygons and circles
     are hit anywhere inside (6067, 5529). touchFriendly() below widens lines/arcs for fingers
     and lets an unselected drawing take taps but not drags, so panning over it still pans.
     Overlays are NOT cleared by setSymbol/setPeriod: resetData (13657) -> _clearData (14579)
     leaves StoreImp._overlays alone; only destroy() clears them (14599). setMarket removes ours.
     Overlay instance fields (OverlayImp 8240-8280): id, name, groupId, paneId, points
     [{timestamp, dataIndex, value}], totalStep, currentStep (-1 = finished, 8237), drawingMode
     ('step'|'continuous'), lock, visible, mode ('normal'|'weak_magnet'|'strong_magnet', applied
     by _coordinateToPoint 8822-8880), extendData, styles, zLevel. createOverlay (15364) takes an
     OverlayCreate and returns the id (or null for an unknown name); an OverlayCreate with points
     is born finished (override 8295-8300), without them it becomes the progress overlay
     (addOverlays 14381). Every key of the create object is merged onto the instance (merge, via
     override 8286), which is how the event hooks and createPointFigures below get there.
     simpleAnnotation renders extendData as its label (12471-12530); simpleTag shows it on the
     y-axis, falling back to the price when it is not set (12537-12575). */

  var GROUP = 'tg';                         // groupId of every overlay the app creates
  var EMIT_DEBOUNCE = 150;
  var HIT = 15;                             // touch slop around lines and arcs, CSS px (== dp)
  var CANCEL_TAP_PX = 5;                    // KLineChart's ManhattanDistance.CancelTap (1381)
  // The 30 tools of the drawing toolbar, plus three built-ins the toolbar does not offer
  // (horizontalSegment, verticalRayLine, verticalSegment) so a saved one still restores.
  var TOOLS = [
    'segment', 'rayLine', 'straightLine', 'arrow', 'horizontalStraightLine', 'horizontalRayLine',
    'verticalStraightLine', 'priceLine', 'horizontalSegment', 'verticalRayLine', 'verticalSegment',
    'parallelStraightLine', 'priceChannelLine',
    'fibonacciLine', 'fibonacciExtension', 'fibonacciSegment', 'fibonacciCircle', 'fibonacciSpiral',
    'fibonacciSpeedResistanceFan', 'gannBox',
    'rect', 'circle', 'triangle', 'parallelogram', 'brush',
    'threeWaves', 'fiveWaves', 'eightWaves', 'anyWaves', 'abcd', 'xabcd',
    'simpleAnnotation', 'simpleTag'
  ];
  var TEXT_TOOLS = { simpleAnnotation: true, simpleTag: true };
  var MODES = { normal: true, weak_magnet: true, strong_magnet: true };
  var PRESS_EVENTS = ['onPressedMoveStart', 'onPressedMoving', 'onPressedMoveEnd'];
  var DATE_LABEL_PADDING = 8;               // overlay.text paddingLeft + paddingRight (buildStyles)
  // Templates whose level labels hug the plot's left edge, where the legend is.
  var EDGE_LABEL_TOOLS = { fibonacciLine: true };

  var dr = {
    sym: null,              // { exchange, ticker } of the market on screen
    restore: 'none',        // 'awaiting' (no setDrawings yet) | 'pending' (no bars yet) | 'applied'
    pendingList: null,      // sanitised drawings waiting for bars
    loadedGen: -1,          // generation whose init bars have arrived
    dirty: false,           // something changed before the restore was applied
    cleared: false,         // clearDrawings ran before the restore was applied
    replace: false,         // this setDrawings repeats an applied one: replace, do not add
    emitTimer: null,
    lastEmitted: null,      // JSON of the last drawingsChanged payload, to skip no-op moves
    stateTimer: null,
    lastState: null,
    clickedId: null,        // the overlay KLineChart has click-selected (onSelected/onDeselected)
    needsTextId: null,
    visible: true,
    mode: 'normal',
    quiet: 0                // > 0 while we remove overlays ourselves: onRemoved must not emit
  };

  function notice(action, payload) {
    if (hasBridge()) {
      global.Native.postMessage(JSON.stringify({
        action: action, payload: payload,
        hostGeneration: nativeHostGeneration,
        targetGeneration: nativeTargetGeneration
      }));
    }
  }

  function later(fn) { setTimeout(function () { if (chart !== null) { fn(); } }, 0); }

  /* A throw-away instance of a registered template: its totalStep, drawingMode and
     createPointFigures. Constructing one touches no chart. */
  var probes = Object.create(null);
  function probe(name) {
    if (!(name in probes)) {
      var Clazz = typeof name === 'string' ? K.getOverlayClass(name) : null;
      probes[name] = Clazz ? new Clazz() : null;
    }
    return probes[name];
  }

  function isTool(name) { return TOOLS.indexOf(name) >= 0 && probe(name) !== null; }

  // [min, max] points of a finished drawing of this template.
  function pointRange(name) {
    var p = probe(name);
    if (p.drawingMode === 'continuous' || p.totalStep > 1000) { return [2, Infinity]; }   // brush, anyWaves
    return [p.totalStep - 1, p.totalStep - 1];
  }

  function num(v) { return typeof v === 'number' && isFinite(v); }

  /* --- layout: where the candle pane's plot is, and how far down its legend reaches */

  // The candle pane's plot area in chart CSS px (== dp; the chart fills the page), or null
  // before the first layout. ChartImp.getSize (15057) returns the main widget's bounding.
  function plotArea() {
    if (chart === null) { return null; }
    var b = chart.getSize(CANDLE_PANE, 'main');
    if (!b || !(b.width > 0) || !(b.height > 0)) { return null; }
    return { left: b.left || 0, top: b.top || 0, width: b.width, height: b.height };
  }

  // Follow screen rotation until a user explicitly zooms or pans. Short series stay centred
  // when the renderer has reached its maximum candle width.
  function fitIndex(width) {
    if (!indexPoints || !width) return;
    if (indexFit && (Math.abs(chart.getBarSpace().bar - indexFit.space) > 0.01 ||
        Math.abs(chart.getOffsetRightDistance() - indexFit.offset) > 1)) return;
    var count = Math.min(dailyIndex ? 60 : 40, indexPoints.length);
    var space = Math.min(40, Math.max(3, (width - 36) / count));
    var offset = Math.min(160, Math.max(30, (width - count * space) / 2));
    if (indexFit && indexFit.space === space && indexFit.offset === offset) return;
    indexFit = {space:space, offset:offset};
    chart.setBarSpace(space);
    chart.setOffsetRightDistance(offset);
  }

  // Bottom of the legend KLineChart paints at the top of the candle pane, in pane px: tooltip
  // offsetTop + the title row + the O/H/L/C row, then a row (or more, once it wraps) per indicator
  // drawn on the candle pane (CandleTooltipView 7385-7440). KLineChart does not report it, so it
  // is worked out from the tooltip styles in buildStyles(); the per-figure width is generous.
  function legendBottom(width) {
    var h = 6 + (6 + 11 + 2) + (2 + 10 + 2);
    if (chart === null) { return h; }
    // On narrow plots OHLC can fill the first row. The archive source wraps below it
    // both on an offline chart and when inspecting an older bar with the crosshair.
    if (archiveActive && width < 420) { h += 2 + 10 + 2; }
    var overlays = chart.getIndicators({ paneId: CANDLE_PANE }) || [];
    if (indexPoints && overlays.length >= 3 && (plotArea() || {}).height < 210) return h + 17;
    overlays.forEach(function (ind) {
      if (indexPoints) {
        var estimate = (ind.figures || []).length * (ind.name === 'EMA' ? 88 : 78);
        h += 17 * Math.max(1, Math.ceil(estimate / Math.max(1, width - 16)));
        return;
      }
      var rowWidth = 70 + 80 * ((ind.figures || []).length);
      h += (4 + 11 + 2) * Math.max(1, Math.ceil(rowWidth / Math.max(1, width - 16)));
    });
    return h;
  }

  // The vendor adds the gaps to the price range before projecting it. Convert a measured
  // legend height to that enlarged range, including the extreme price mark's own text.
  // Only refit subpanes when their set or available height changes, preserving manual drags.
  var panelSignature = '', fitFrame = 0;
  // The engine measures new panes in a microtask. Even one frame at zero height
  // leaves the candle layout stuck, so reserve space before that measurement.
  function fitPanes(height) {
    if (!chart || height <= 0) return;
    var panels = chart.getIndicators().filter(function (i) { return i.paneId !== CANDLE_PANE; });
    var signature = (indexPoints ? 'i' : 'm') + height + ':' + panels.map(function (i) { return i.paneId; }).join(',');
    if (signature === panelSignature) return;
    panelSignature = signature;
    var usable = Math.max(1, height - 20 - panels.length);
    var target = Math.max(1, Math.floor(usable * 0.44 / Math.max(1, panels.length)));
    panels.forEach(function (ind) {
      var paneHeight = Math.min(ind.id === oiId ? 85 : 90, target);
      chart.setPaneOptions({
        id: ind.paneId, height: paneHeight,
        minHeight: Math.min(40, target), dragEnabled: true
      });
      if (indexPoints) {
        var top = Math.min(19, Math.floor(paneHeight * 0.47));
        var usableHeight = Math.max(1, paneHeight - top - 3);
        chart.overrideYAxis({paneId: ind.paneId, gap: {
          top: Math.ceil(paneHeight * top / usableHeight), bottom: Math.ceil(paneHeight * 3 / usableHeight)
        }});
      }
    });
  }
  function fitLayout() {
    if (!chart) return;
    fitPanes(chart.getSize().height);
    if (fitFrame) return;
    fitFrame = requestAnimationFrame(function () {
      fitFrame = 0;
      if (!chart) return;
      fitPanes(chart.getSize().height);
      requestAnimationFrame(function () {
        var area = plotArea();
        if (!area) return;
        fitIndex(area.width);
        var h = area.height, labelSpace = legendBottom(area.width) + 15;
        var top = Math.min(h * 0.45, labelSpace);
        // Keep the OHLC legend readable even when subpanes or larger system text reduce
        // the chart height. The high is still available in the legend and on the axis.
        var showHigh = top >= labelSpace;
        if (chart.getStyles().candle.priceMark.high.show !== showHigh) {
          chart.setStyles({ candle: { priceMark: { high: { show: showHigh } } } });
        }
        var bottom = archiveActive && h >= 240 ? 38 : Math.min(20, h * 0.11);
        var free = Math.max(1, h - top - bottom);
        var pad = { top: Math.ceil(h * top / free), bottom: Math.ceil(h * bottom / free) };
        var axis = chart.getYAxes({paneId: CANDLE_PANE})[0];
        if (axis && (axis.gap.top !== pad.top || axis.gap.bottom !== pad.bottom)) {
          chart.overrideYAxis({ paneId: CANDLE_PANE, gap: pad });
        }
        input.layoutChanged();
        stateSoon();
      });
    });
  }

  function shallowCopy(o) {
    var copy = {}, k;
    for (k in o) { if (Object.prototype.hasOwnProperty.call(o, k)) { copy[k] = o[k]; } }
    return copy;
  }

  // A text figure with its labels moved to the plot's right edge when any of them would sit on
  // the legend; the figure is copied, never changed in place. Only for labels drawn at the left
  // edge (EDGE_LABEL_TOOLS). The right edge is the empty area past the last bar
  // (setOffsetRightDistance in boot), so the moved labels cover little.
  function clearOfLegend(figure, bounding) {
    var attrs = [].concat(figure.attrs || []), band = legendBottom(bounding.width), hit = false;
    attrs.forEach(function (a) {
      if (!a) { return; }
      var top = a.baseline === 'bottom' ? a.y - (11 + 6) : a.y;   // text size + paddingTop/Bottom
      if (top < band) { hit = true; }
    });
    if (!hit) { return figure; }
    var copy = shallowCopy(figure);
    copy.attrs = attrs.map(function (a) {
      if (!a) { return a; }
      var moved = shallowCopy(a);
      moved.x = bounding.width - 4;
      moved.align = 'right';
      return moved;
    });
    return copy;
  }

  var measureCtx;
  function labelWidth(text, size) {
    if (measureCtx === undefined) {
      try { measureCtx = document.createElement('canvas').getContext('2d'); } catch (e) { measureCtx = null; }
    }
    if (!measureCtx) { return text.length * 6.5; }
    measureCtx.font = 'normal ' + (size || 11) + 'px ' + FAM;
    return measureCtx.measureText(text).width;
  }

  function pad2(n) { return (n < 10 ? '0' : '') + n; }

  // The crosshair's date format, through KLineChart's own formatter (timezone-aware) when the
  // internal StoreImp.getInnerFormatter (13353) is there, else in the page's local time.
  function formatPointDate(timestamp) {
    var store = typeof chart.getChartStore === 'function' ? chart.getChartStore() : null;
    if (store && typeof store.getInnerFormatter === 'function') {
      return store.getInnerFormatter().formatDate(timestamp, 'YYYY-MM-DD HH:mm', 'crosshair');
    }
    var d = new Date(timestamp);
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()) + ' ' +
      pad2(d.getHours()) + ':' + pad2(d.getMinutes());
  }

  /* The time-axis marks of a selected drawing: KLineChart's default (OverlayXAxisView 11138-11165:
     a band between the outer points and each point's date centred under it), except that a date
     is kept whole inside the plot. The template's own createXAxisFigures, if any, still runs. */
  function pointDates(original) {
    return function (params) {
      var overlay = params.overlay, cs = params.coordinates || [], out = [];
      if (chart !== null && overlay.id === dr.clickedId && cs.length > 0) {
        var bounding = params.bounding, limit = bounding.width;
        var left = Infinity, right = -Infinity, labels = [];
        cs.forEach(function (c, i) {
          left = Math.min(left, c.x);
          right = Math.max(right, c.x);
          var pt = overlay.points[i];
          if (!pt || !num(pt.timestamp)) { return; }
          var text = formatPointDate(pt.timestamp);
          var half = (labelWidth(text) + DATE_LABEL_PADDING) / 2;
          var x = Math.max(half, Math.min(c.x, limit - half));
          labels.push({ type: 'text', attrs: { x: x, y: 0, text: text, align: 'center' }, ignoreEvent: true });
        });
        if (cs.length > 1) {
          out.push({ type: 'rect', attrs: { x: left, y: 0, width: right - left, height: bounding.height }, ignoreEvent: true });
        }
        // Nearby points can force dates on top of each other.
        // Give the newest point priority and keep only labels with a clear interval.
        var kept = [];
        labels.reverse().forEach(function (l) {
          if (kept.every(function (k) {
            return Math.abs(l.attrs.x - k.attrs.x) > (labelWidth(l.attrs.text) + labelWidth(k.attrs.text)) / 2 + DATE_LABEL_PADDING;
          })) kept.push(l);
        });
        if (!input.precise()) out = out.concat(kept);
      }
      if (typeof original === 'function') { out = out.concat([].concat(original.call(this, params) || [])); }
      return out;
    };
  }

  /* --- touch hit area: an invisible figure KLineChart hit-tests like any other */

  function nearSegment(p, a, b) {
    var dx = b.x - a.x, dy = b.y - a.y, len2 = dx * dx + dy * dy, t = 0;
    if (len2 > 0) { t = Math.max(0, Math.min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2)); }
    var ex = a.x + t * dx - p.x, ey = a.y + t * dy - p.y;
    return ex * ex + ey * ey <= HIT * HIT;
  }

  function nearArc(p, arc) {
    if (!(arc.r > 0)) { return false; }
    var dx = p.x - arc.x, dy = p.y - arc.y;
    if (Math.abs(Math.sqrt(dx * dx + dy * dy) - arc.r) > HIT) { return false; }
    var full = 2 * Math.PI, span = arc.endAngle - arc.startAngle, slack = HIT / arc.r;
    if (span >= full) { return true; }
    var delta = ((Math.atan2(dy, dx) - arc.startAngle) % full + full) % full;
    return delta <= span + slack || delta >= full - slack;
  }

  K.registerFigure({
    name: 'tgHit',
    checkEventOn: function (p, attrs) {
      var list = [].concat(attrs), i, j, cs;
      for (i = 0; i < list.length; i++) {
        if (list[i].arc) {
          if (nearArc(p, list[i].arc)) { return true; }
          continue;
        }
        cs = list[i].coordinates;
        for (j = 1; j < cs.length; j++) {
          if (nearSegment(p, cs[j - 1], cs[j])) { return true; }
        }
      }
      return false;
    },
    draw: function () {}
  });

  function hitAttrs(name, figure) {
    var out = [];
    [].concat(figure.attrs || []).forEach(function (a) {
      if (!a) { return; }
      if (figure.type === 'arc') { out.push({ arc: a }); return; }
      var cs = a.coordinates;
      if (!cs || cs.length < 2) { return; }
      // simpleAnnotation: stretch the stem over the label above it.
      if (name === 'simpleAnnotation') { cs = [cs[0], { x: cs[1].x, y: cs[1].y - 22 }]; }
      out.push({ coordinates: cs });
    });
    return out;
  }

  /* Wraps a template's createPointFigures:
     - lines and arcs get a HIT-wide invisible twin ('tgHit'); annotations and tags, whose own
       figures all ignore events, get one along their stem/line so they can be selected at all;
     - an overlay that is not selected ignores presses (taps still select it), so a pan that
       starts on a drawing pans. Select first, then drag - the handles appear on selection. */
  function touchFriendly(name, original) {
    return function (params) {
      var figures = [].concat((original ? original.call(this, params) : null) || []);
      var selected = params.overlay.id === dr.clickedId;
      var out = [], hits = [];
      figures.forEach(function (f) {
        if (!f) { return; }
        var hittable = f.ignoreEvent !== true;
        if (f.type === 'text' && EDGE_LABEL_TOOLS[name]) { f = clearOfLegend(f, params.bounding); }
        if (f.type === 'polygon' && name === 'simpleAnnotation') {
          // Keep the solid arrowhead in the current theme, including restored and active drawings.
          f.styles = Object.assign({}, f.styles, { color: drawingColor(params.overlay.tgStyle) });
        }
        if (hittable && !selected) {
          var copy = {}, k;
          for (k in f) { if (Object.prototype.hasOwnProperty.call(f, k)) { copy[k] = f[k]; } }
          copy.ignoreEvent = PRESS_EVENTS;
          f = copy;
        }
        out.push(f);
        if ((hittable || TEXT_TOOLS[name]) && (f.type === 'line' || f.type === 'arc')) {
          hits = hits.concat(hitAttrs(name, f));
        }
      });
      if (hits.length > 0) {
        out.push({ type: 'tgHit', attrs: hits, ignoreEvent: selected ? false : PRESS_EVENTS });
      }
      return out;
    };
  }

  /* --- the drawings in the store */

  function ours() { return chart === null ? [] : chart.getOverlays({ groupId: GROUP }); }

  function finishedById(id) {
    var list = ours(), i;
    for (i = 0; i < list.length; i++) {
      if (list[i].id === id && !list[i].isDrawing()) { return list[i]; }
    }
    return null;
  }

  function progress() {
    var list = ours(), i;
    for (i = 0; i < list.length; i++) { if (list[i].isDrawing()) { return list[i]; } }
    return null;
  }

  function hasText(o) { return typeof o.extendData === 'string' && o.extendData.length > 0; }

  function finished(o) {
    if (o.paneId !== CANDLE_PANE || !isTool(o.name)) { return false; }
    var range = pointRange(o.name), pts = o.points || [], i;
    if (pts.length < range[0] || pts.length > range[1]) { return false; }
    for (i = 0; i < pts.length; i++) {
      if (!pts[i] || !num(pts[i].timestamp) || !num(pts[i].value)) { return false; }
    }
    return true;
  }

  function serialise() {
    var out = [];
    ours().forEach(function (o) {
      if (o.isDrawing() || o.id === dr.needsTextId || !finished(o)) { return; }
      out.push({
        name: o.name,
        points: input.savedPoints(o).map(function (p) { return { timestamp: p.timestamp, value: p.value }; }),
        lock: !!o.lock,
        mode: MODES[o.mode] ? o.mode : 'normal',
        text: TEXT_TOOLS[o.name] && hasText(o) ? o.extendData : null,
        style: o.tgStyle || null
      });
    });
    return out;
  }

  var input = global.tgDrawingInput({
    chart: function () { return chart; }, plot: plotArea, legend: legendBottom, state: stateSoon,
    deselect: deselect, changed: changed, hasDrawings: function () { return dr.visible && ours().length > 0; },
    progress: progress, selected: function () { return dr.clickedId ? finishedById(dr.clickedId) : null; }
  });

  // Persist semantic palette slots. The same saved drawing remains readable in both themes.
  function cleanStyle(s) {
    if (!s || !Number.isInteger(s.color) || s.color < 0 || s.color > 5 ||
        !Number.isInteger(s.width) || s.width < 1 || s.width > 4) return null;
    return { color: s.color, width: s.width, dashed: s.dashed === true };
  }
  function drawingColor(s) {
    return s ? [theme.draw, theme.up, theme.down, theme === DARK_THEME ? theme.lines[1] : '#795300',
      theme === DARK_THEME ? '#A58CF0' : theme.lines[3], theme.axisText][s.color] : theme.draw;
  }
  function styleOptions(s) {
    var c = drawingColor(s), type = s.dashed ? 'dashed' : 'solid';
    var stroke = { color: c, size: s.width, style: type };
    var fill = { color: c + '26', borderColor: c, borderSize: s.width, borderStyle: type };
    return {
      line: stroke, arc: stroke, rect: fill, polygon: fill, circle: fill,
      point: { color: c, activeColor: c }, text: { borderColor: c, borderSize: s.width, style: 'stroke_fill' }
    };
  }
  function applyStyle(o, s) {
    chart.overrideOverlay({ id: o.id, tgStyle: s, styles: styleOptions(s) });
  }
  function displayedStyle(o) {
    if (!o) return null;
    // Text and tag templates start with a dashed stem. Reflect it without overriding
    // the template or writing a style to older drawings before the user makes a choice.
    if (o.tgStyle) return o.tgStyle;
    return o.styles && o.styles.line && o.styles.line.style === 'dashed'
      ? { color: 0, width: 1, dashed: true } : null;
  }

  // History is session-local and belongs to exactly one chart target. Capture completed edits
  // synchronously, independently of the debounced Room save. Bound even large brush sessions.
  var undo = [], redo = [], baseline = null;
  function remember(stack, value) {
    stack.push(value);
    var size = 0;
    for (var i = stack.length - 1; i >= 0; --i) {
      size += stack[i].length;
      if (stack.length - i > 40 || size > 2000000) { stack.splice(0, i + 1); break; }
    }
  }
  function resetHistory() {
    undo = []; redo = []; baseline = JSON.stringify(serialise());
  }
  function checkpoint() {
    if (baseline === null || dr.restore !== 'applied') return;
    var now = JSON.stringify(serialise());
    if (now === baseline) return;
    remember(undo, baseline); redo = []; baseline = now;
    stateSoon();
  }
  function travel(from, to) {
    if (!from.length || dr.needsTextId || progress() || input.editingPoint() >= 0 || dr.restore !== 'applied') return;
    input.clear(); deselect();
    remember(to, baseline);
    removeQuietly({ groupId: GROUP });
    JSON.parse(from.pop()).forEach(function (spec) { createDrawing(spec.name, spec); });
    baseline = JSON.stringify(serialise());
    changed(); stateSoon();
  }

  function payloadNow() {
    return { exchange: dr.sym.exchange, ticker: dr.sym.ticker, drawings: serialise() };
  }

  function flushEmit() {
    if (dr.emitTimer !== null) { clearTimeout(dr.emitTimer); dr.emitTimer = null; }
    if (chart === null || dr.sym === null || dr.restore !== 'applied') { return; }
    var payload = payloadNow();
    var json = JSON.stringify(payload);
    if (json === dr.lastEmitted) { return; }
    dr.lastEmitted = json;
    notice('drawingsChanged', payload);
  }

  // A finished change: persist it ~150 ms later (moves fire in bursts), never before the saved
  // drawings for this market are back on the chart - that would overwrite them.
  function changed() {
    if (dr.sym === null) { return; }
    if (dr.restore !== 'applied') { dr.dirty = true; return; }
    if (dr.emitTimer !== null) { clearTimeout(dr.emitTimer); }
    checkpoint();
    dr.emitTimer = setTimeout(flushEmit, EMIT_DEBOUNCE);
  }

  function stateNow() {
    var list = ours(), pr = null, sel = null, count = 0, text = null, textTool = null;
    list.forEach(function (o) {
      if (o.isDrawing()) { pr = o; return; }
      count++;
      if (o.id === dr.clickedId) { sel = o; }
      if (o.id === dr.needsTextId) { text = o.id; textTool = o.name; }
    });
    // Where the Compose strip may go: only while it is shown, so plain panning never re-sends it.
    var area = (pr !== null || sel !== null) ? plotArea() : null;
    return {
      drawing: pr !== null,
      tool: pr !== null ? pr.name : null,
      draftId: pr ? pr.id : null,
      draftStyle: displayedStyle(pr),
      selectedId: sel !== null ? sel.id : null,
      selectedName: sel !== null ? sel.name : null,
      selectedLocked: sel !== null ? !!sel.lock : false,
      selectedStyle: displayedStyle(sel),
      pointCount: input.pointCount(sel),
      editingPoint: input.editingPoint(),
      canUndo: undo.length > 0 && !pr && !text && input.editingPoint() < 0,
      canRedo: redo.length > 0 && !pr && !text && input.editingPoint() < 0,
      precise: input.precise(),
      step: pr ? pr.currentStep : 0,
      steps: pr && !pr.isContinuousDrawingMode() && pr.totalStep < 1000 ? pr.totalStep - 1 : 0,
      raised: input.raised(),
      count: count,
      needsTextId: text,
      needsTextTool: textTool,
      visible: dr.visible,
      plotLeft: area !== null ? Math.round(area.left) : 0,
      plotBottom: area !== null ? Math.round(area.top + area.height) : 0,
      plotWidth: area !== null ? Math.round(area.width) : 0,
      // Bottom of the candle legend (title, O/H/L/C, main-pane indicators): the strip stays below it.
      legendBottom: area !== null ? Math.round(area.top + legendBottom(area.width)) : 0
    };
  }

  // With no crosshair the library uses the last row, even when it is offscreen.
  // Keep the title/source visible and show values for the touched reading only.
  function historicalLegend(row) {
    return row.next ? candleLegend() : [];
  }

  function emitState() {
    dr.stateTimer = null;
    if (chart === null) { return; }
    // A latest-value tag clamped to an earlier chart's edge can cover the legend
    // and imply a price that never occurred in that historical window.
    if (archiveActive) {
      updateArchiveMarks();
    } else if (indexPoints && chart.getDataList().length) {
      var showLast = chart.getVisibleRange().to >= chart.getDataList().length;
      if (chart.getStyles().candle.priceMark.last.show !== showLast) {
        chart.setStyles({
          candle: {
            priceMark: { last: { show: showLast } },
            tooltip: { legend: { template: showLast ? candleLegend() : historicalLegend } }
          },
          indicator: { tooltip: { showRule: showLast ? 'always' : 'follow_cross' } }
        });
      }
    }
    var state = stateNow();
    var json = JSON.stringify(state);
    if (json === dr.lastState) { return; }
    dr.lastState = json;
    notice('drawingState', state);
  }

  // Coalesced and deferred: KLineChart fires onDrawEnd before it click-selects the new drawing.
  function stateSoon() {
    if (dr.stateTimer === null) { dr.stateTimer = setTimeout(emitState, 0); }
  }

  function removeQuietly(filter) {
    dr.quiet++;
    try { chart.removeOverlay(filter); } finally { dr.quiet--; }
  }

  // Clears KLineChart's click selection. ChartImp.getChartStore (14718) and
  // StoreImp.setClickOverlayInfo (14543) are not in the public d.ts; both are guarded.
  function deselect() {
    dr.clickedId = null;
    if (chart === null || typeof chart.getChartStore !== 'function') { return; }
    var store = chart.getChartStore();
    var none = function () { return false; };
    if (store && typeof store.setClickOverlayInfo === 'function') {
      store.setClickOverlayInfo(
        { paneId: CANDLE_PANE, overlay: null, figureType: 'none', figureIndex: -1, figure: null }, none, none);
    }
    // A finger leaves KLineChart's hover info on the last overlay it touched, and point handles
    // are drawn for the hovered overlay too (drawDefaultFigures 8996-8998): clear it as well, so
    // a share right after a deselect shows no handles. StoreImp.setHoverOverlayInfo (14504).
    if (store && typeof store.setHoverOverlayInfo === 'function') {
      store.setHoverOverlayInfo(
        { paneId: CANDLE_PANE, overlay: null, figureType: 'none', figureIndex: -1, figure: null }, none, none);
    }
  }

  /* --- event hooks put on every overlay the app creates */

  function onSelected(e) { dr.clickedId = e.overlay.id; stateSoon(); }

  function onDeselected(e) {
    if (dr.clickedId === e.overlay.id) {
      dr.clickedId = null;
      // A touch on empty space clears click selection, but the renderer also keeps
      // independent hover handles and would otherwise replace them with a crosshair.
      var owner = chart;
      Promise.resolve().then(function () {
        if (chart !== owner || !chart || dr.clickedId || progress()) return;
        input.cancelEdit();
        deselect();
        chart.getChartStore().setCrosshair(undefined);
        chart.updatePane(1);
      });
    }
    stateSoon();
  }

  function onDrawEnd(e) {
    var o = e.overlay;
    if (!finished(o)) {
      // Too few points (a double tap), a point on an axis, or drawn in an indicator pane:
      // drop it and keep the same tool armed.
      var id = o.id, name = o.name, style = o.tgStyle, precise = input.precise(), gen = generation;
      later(function () {
        if (gen !== generation) return;
        removeQuietly({ id: id });
        // A stray brush tap is still the same drawing attempt. Keep the chosen stroke
        // without applying it to a different tool or creating an undo entry.
        if (dr.visible && progress() === null) {
          createDrawing(name, null, style);
          input.start(precise);
        }
        stateSoon();
      });
      return;
    }
    if (TEXT_TOOLS[o.name] && !hasText(o)) { dr.needsTextId = o.id; } else { changed(); }
    // A mouse click or freehand stroke can finish inside the renderer without input.place().
    // It may still select the overlay synchronously after this callback.
    var owner = chart;
    Promise.resolve().then(function () {
      if (chart !== owner || !chart || progress() || (dr.clickedId && dr.clickedId !== o.id)) return;
      deselect();
      chart.getChartStore().setCrosshair(undefined);
      chart.updatePane(1);
      stateSoon();
    });
    stateSoon();
  }

  function onPressedMoveEnd() {
    // The renderer schedules inertia at the end of the same event, even for
    // some overlay drags. A point or line edit must not pan the time axis.
    if (chart && chart._chartEvent) chart._chartEvent._startScrollCoordinate = null;
    input.stopFling();
    changed();
  }

  function onRemoved(e) {
    if (e.overlay.id === dr.needsTextId) { dr.needsTextId = null; }
    if (e.overlay.id === dr.clickedId) { dr.clickedId = null; }
    // The engine invokes onRemoved before removing the item from its store.
    if (dr.quiet === 0) { Promise.resolve().then(changed); }
    stateSoon();
  }

  // spec: null for a new interactive drawing, else a sanitised saved drawing.
  function createDrawing(name, spec, draftStyle) {
    var p = probe(name);
    if (chart === null || p === null) { return null; }
    var create = {
      name: name,
      groupId: GROUP,
      paneId: CANDLE_PANE,
      lock: spec !== null ? spec.lock : false,
      // Always the page's current magnet, restored drawings included: a setMagnet that ran while
      // the restore was still waiting for bars must reach them too ("overrides all existing").
      mode: dr.mode,
      visible: dr.visible,
      createPointFigures: touchFriendly(name, p.createPointFigures),
      onDrawEnd: onDrawEnd,
      onPressedMoveEnd: onPressedMoveEnd,
      onSelected: onSelected,
      onDeselected: onDeselected,
      onRemoved: onRemoved
    };
    if (p.needDefaultXAxisFigure) {                    // the dates of a selected drawing, kept readable
      create.needDefaultXAxisFigure = false;
      create.createXAxisFigures = pointDates(p.createXAxisFigures);
    }
    if (TEXT_TOOLS[name]) {
      create.needDefaultPointFigure = true;            // a draggable anchor once selected
      create.extendData = spec !== null ? spec.text : null;
    }
    if (spec !== null) { create.points = spec.points; }
    var style = spec ? spec.style : draftStyle;
    if (style) { create.tgStyle = style; create.styles = styleOptions(style); }
    return chart.createOverlay(create);
  }

  function sanitise(list) {
    var out = [];
    (Array.isArray(list) ? list : []).forEach(function (d) {
      if (!d || typeof d !== 'object' || !isTool(d.name) || !Array.isArray(d.points)) { return; }
      var points = [], ok = true;
      d.points.forEach(function (p) {
        if (p && num(p.timestamp) && num(p.value)) {
          points.push({ timestamp: p.timestamp, value: p.value });
        } else { ok = false; }
      });
      var range = pointRange(d.name);
      if (!ok || points.length < range[0] || points.length > range[1]) { return; }
      out.push({
        name: d.name,
        points: points,
        lock: d.lock === true,
        style: cleanStyle(d.style),
        mode: MODES[d.mode] ? d.mode : 'normal',
        text: TEXT_TOOLS[d.name] && typeof d.text === 'string' && d.text.length > 0 ? d.text : null
      });
    });
    return out;
  }

  function applyRestore() {
    var list = dr.cleared ? [] : (dr.pendingList || []);
    dr.pendingList = null;
    dr.cleared = false;
    input.cancelEdit();
    deselect();
    // A repeated setDrawings for the same market replaces the restored set. The first one keeps
    // what the user drew while Room was still loading (dr.dirty) and adds the saved set to it.
    if (dr.replace) {
      ours().forEach(function (o) { if (!o.isDrawing()) { removeQuietly({ id: o.id }); } });
    }
    dr.replace = false;
    list.forEach(function (d) { createDrawing(d.name, d); });
    dr.restore = 'applied';
    resetHistory();
    dr.lastEmitted = JSON.stringify(payloadNow());
    if (dr.dirty) { dr.dirty = false; dr.lastEmitted = null; changed(); }   // what Room has differs
    stateSoon();
  }

  // Called when the init getBars of generation `gen` has put bars on the chart.
  function barsDelivered(gen) {
    dr.loadedGen = gen;
    if (dr.restore === 'pending') { applyRestore(); }
  }

  // Runs at the top of setMarket, while dr.sym is still the market being left.
  function drawingsBeforeSwap(sym) {
    input.clear();
    flushEmit();                                   // the last edit belongs to the old market
    deselect();
    if (chart !== null) { removeQuietly({ groupId: GROUP }); }
    resetHistory();
    dr.sym = { exchange: sym.exchange, ticker: sym.ticker };
    dr.restore = 'awaiting';
    dr.pendingList = null;
    dr.dirty = false;
    dr.cleared = false;
    dr.replace = false;
    dr.lastEmitted = null;
    dr.needsTextId = null;
    dr.lastState = null;                           // Kotlin resets its mirror on a swap: resend
    stateSoon();
  }

  var drawingApi = {
    /** payload = {exchange, ticker, drawings:[{name, points:[{timestamp, value}], lock, mode, text}]} */
    setDrawings: function (payload) {
      if (chart === null || dr.sym === null || !payload ||
          payload.exchange !== dr.sym.exchange || payload.ticker !== dr.sym.ticker) {
        note('warn', 'setDrawings ignored: not the current market');
        return;
      }
      dr.pendingList = sanitise(payload.drawings);
      dr.replace = dr.replace || dr.restore === 'applied';
      dr.restore = 'pending';
      if (dr.loadedGen === generation) { applyRestore(); }
    },

    /** name = an overlay template name from TOOLS */
    startDrawing: function (name, precise) {
      if (chart === null || !isTool(name)) { note('warn', 'startDrawing: unknown tool ' + name); return; }
      drawingApi.cancelDrawing();
      deselect();
      if (!dr.visible) { drawingApi.setDrawingsVisible(true); }   // never draw into hidden drawings
      createDrawing(name, null);
      input.start(precise);
      stateSoon();
    },

    cancelDrawing: function () {
      input.clear();
      var p = progress();
      if (p !== null) { removeQuietly({ id: p.id }); }
      stateSoon();
    },

    /** mode = 'none' | 'weak_magnet' | 'strong_magnet' */
    setMagnet: function (mode) {
      var m = (mode === 'none') ? 'normal' : mode;
      if (!MODES[m]) { return; }
      dr.mode = m;
      // Not a drawing change: no drawingsChanged. Kotlin restores every drawing with the current
      // magnet anyway, and the next real change saves the new mode with it.
      if (chart !== null) { chart.overrideOverlay({ groupId: GROUP, mode: m }); }
      input.preview();
    },

    setDrawingsVisible: function (visible) {
      dr.visible = !!visible;
      // Hiding also disarms the tool: an invisible in-progress drawing would still take taps and
      // end up saved without the user ever seeing it.
      if (!dr.visible) { drawingApi.cancelDrawing(); deselect(); }
      if (chart !== null) { chart.overrideOverlay({ groupId: GROUP, visible: dr.visible }); }
      stateSoon();
    },

    removeSelectedDrawing: function () {
      var o = finishedById(dr.clickedId);
      if (o === null) { return; }
      input.cancelEdit();
      deselect();
      chart.removeOverlay({ id: o.id });              // onRemoved -> drawingsChanged
      stateSoon();
    },

    toggleSelectedLock: function () {
      var o = finishedById(dr.clickedId);
      if (o === null) { return; }
      input.cancelEdit();
      chart.overrideOverlay({ id: o.id, lock: !o.lock });
      changed();
      stateSoon();
    },

    deselectDrawing: function () { input.cancelEdit(); deselect(); stateSoon(); },

    clearDrawings: function () {
      if (chart === null) { return; }
      input.clear();
      deselect();
      removeQuietly({ groupId: GROUP });
      dr.needsTextId = null;
      if (dr.restore !== 'applied') { dr.cleared = true; }
      changed();
      stateSoon();
    },

    /** id = overlay id from drawingState.needsTextId / selectedId; text = the label ('' = none) */
    setDrawingText: function (id, text) {
      var o = finishedById(id);
      if (o === null || !TEXT_TOOLS[o.name]) { return; }
      var t = (typeof text === 'string') ? text : '';
      chart.overrideOverlay({ id: id, extendData: t.length > 0 ? t : null });
      if (dr.needsTextId === id) { dr.needsTextId = null; }
      changed();
      stateSoon();
    },

    removeDrawing: function (id) {
      var o = finishedById(id);
      if (o === null) { return; }
      if (dr.clickedId === id) { input.cancelEdit(); deselect(); }
      chart.removeOverlay({ id: id });                // onRemoved -> drawingsChanged
      stateSoon();
    }
  };

  // The WebView can be torn down inside the debounce window: persist on the way out.
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'hidden') { flushEmit(); }
  });

  /* While a drawing is being placed, a tap outside the candle pane's plot (price axis, time axis,
     an indicator pane) would still become its next point: the y-axis widget of the same pane
     places it with the tapped price and no timestamp (at the plot's far left), another pane takes
     the drawing over (mouseClickEvent 8507-8524). Such gestures are swallowed here, in the
     window's capture phase, before KLineChart's listeners on the chart element see them. */
  var guard = { touch: false };

  function outsidePlot(clientX, clientY) {
    var area = plotArea(), host = document.getElementById('chart');
    if (area === null || host === null) { return false; }
    var r = host.getBoundingClientRect(), x = clientX - r.left, y = clientY - r.top;
    return x < area.left || x >= area.left + area.width || y < area.top || y >= area.top + area.height;
  }

  function placingOutside(clientX, clientY) {
    return chart !== null && progress() !== null && outsidePlot(clientX, clientY);
  }

  function guardTouch(e) {
    if (e.type === 'touchstart' && e.touches.length === 1) {
      guard.touch = placingOutside(e.touches[0].clientX, e.touches[0].clientY);
    }
    if (!guard.touch) { return; }
    e.stopPropagation();
    if (e.type === 'touchend' || e.type === 'touchcancel') {
      if (e.cancelable) { e.preventDefault(); }      // no compatibility mouse events either
      if (e.touches.length === 0) { guard.touch = false; }
    }
  }

  function guardMouse(e) {
    if (placingOutside(e.clientX, e.clientY)) { e.stopPropagation(); }
  }

  ['touchstart', 'touchmove', 'touchend', 'touchcancel'].forEach(function (type) {
    window.addEventListener(type, guardTouch, { capture: true, passive: false });
  });
  ['mousedown', 'mouseup', 'click', 'dblclick'].forEach(function (type) {
    window.addEventListener(type, guardMouse, true);
  });

  /* Android sends ACTION_CANCEL (touchcancel) when a system gesture or a parent view takes a
     touch over mid-gesture. KLineChart only clears its long-tap timer then (EventHandlerImp._init
     1838): no mouseUpEvent (8595), so a moved drawing never reaches onPressedMoveEnd - it would
     sit at its new place unsaved - and a brush stroke stays in progress, the next drag joined to
     it. Its handler also keeps the cancelled touch as active (_activeTouchId, 1759-1761) and
     ignores the next touchstart. A gesture that moved is therefore replayed as a lift on the root
     element KLineChart listens on (_touchEndHandler 1666): it ends the drag or the stroke and
     resets the handler exactly like a real one, and no tap fires because it moved (1628-1636).
     A cancel without movement cannot be replayed (it would become a tap, i.e. a point of the
     drawing being placed); only its drawing-side effects are undone here. */
  var gesture = { x: 0, y: 0, moved: false, seen: false };

  window.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1) { return; }
    var t = e.touches[0];
    // guardTouch (registered before) has decided already whether the chart sees this gesture.
    gesture = { x: t.clientX, y: t.clientY, moved: false, seen: !guard.touch };
  }, true);

  window.addEventListener('touchmove', function (e) {
    var t = e.touches[0];
    if (t && Math.abs(t.clientX - gesture.x) + Math.abs(t.clientY - gesture.y) >= CANCEL_TAP_PX) {
      gesture.moved = true;
    }
  }, true);

  function touchCancelled(e) {
    if (chart === null || typeof chart.getChartStore !== 'function') { return; }
    var t = e.changedTouches && e.changedTouches.length > 0 ? e.changedTouches[0] : null;
    var replay = gesture.seen && gesture.moved && t !== null && typeof TouchEvent === 'function';
    gesture.seen = false;
    if (replay) {
      try {
        document.documentElement.dispatchEvent(new TouchEvent('touchend',
          { bubbles: true, cancelable: true, changedTouches: [t], touches: [], targetTouches: [] }));
        stateSoon();
        return;
      } catch (err) { note('warn', 'touchcancel replay failed: ' + err); }
    }
    var store = chart.getChartStore(), pr = progress();
    if (pr !== null && typeof pr.isContinuousDrawingMode === 'function' &&
        pr.isContinuousDrawingMode() && !pr.isStart()) {
      pr.forceComplete();
      store.progressOverlayComplete();
      onDrawEnd({ chart: chart, overlay: pr });       // too few points: dropped, tool re-armed
    }
    var info = typeof store.getPressedOverlayInfo === 'function' ? store.getPressedOverlayInfo() : null;
    if (info && info.overlay) {
      if (info.overlay.groupId === GROUP) { changed(); }
      store.setPressedOverlayInfo(
        { paneId: info.paneId, overlay: null, figureType: 'none', figureIndex: -1, figure: null });
    }
    stateSoon();
  }
  window.addEventListener('touchcancel', touchCancelled, true);

  // The engine has no dedicated Y-range action. Read the resulting state after its gesture
  // handlers run, including double-tap resets on an individual axis.
  var lastAutomatic = null, scaleFrame = 0;
  function reportAutoScale() {
    scaleFrame = 0;
    if (chart === null) { return; }
    var automatic = chart.getYAxes({ paneId: CANDLE_PANE }).every(function (axis) { return axis.getAutoCalcTickFlag(); });
    if (lastAutomatic !== automatic) {
      lastAutomatic = automatic;
      notice('scaleState', { automatic: automatic });
    }
  }
  function queueScaleReport(e) {
    if (e && e.type === 'mousemove' && !e.buttons) { return; }
    if (!scaleFrame) { scaleFrame = requestAnimationFrame(reportAutoScale); }
  }
  ['touchmove', 'touchend', 'touchcancel', 'mousemove', 'mouseup', 'dblclick', 'wheel'].forEach(function (type) {
    window.addEventListener(type, queueScaleReport, { capture: true, passive: true });
  });

  /* --------------------------------------------------------------- boot */

  // Keep the text centred on its actual time. A clipped leading day digit can
  // make the axis appear to show the wrong date on a narrow phone.
  K.registerXAxis({ name: 'tg_time', createTicks: function (params) {
    var width = params.bounding.width;
    if (indexPoints && chart && chart.getDataList().length) {
      // Use only visible calendar dates with an actual observation. The engine's generic spacing
      // assumes a 19-character datetime and may put the only tick in empty future space.
      var store = chart.getChartStore(), right = width, ticks = [];
      var monthly = chart.getPeriod().type === 'month';
      var longSeries = new Date(indexPoints[0].timestamp).getUTCFullYear() !==
        new Date(indexPoints[indexPoints.length - 1].timestamp).getUTCFullYear();
      var months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
      for (var i = Math.min(indexPoints.length, params.range.to) - 1; i >= Math.max(0, params.range.from); i--) {
        var x = store.dataIndexToCoordinate(i);
        if (x + 14 > right) continue;
        var timestamp = indexPoints[i].timestamp, date = new Date(timestamp), m = months[date.getUTCMonth()];
        var label = (monthly ? '' : date.getUTCDate() + ' ') + m;
        if (monthly || longSeries) label += ' ' + date.getUTCFullYear();
        var margin = labelWidth(label, 10) / 2 + 3;
        if (x - margin < 0 || x + margin > right) continue;
        ticks.unshift({coord:x, value:timestamp, text:label});
        right = x - margin - 14;
      }
      if (ticks.length) return ticks;
    }
    if (datedWindow && chart && chart.getDataList().length) {
      var rows = chart.getDataList(), store = chart.getChartStore(), right = width, ticks = [];
      // A detached window has a hard end. Ticks in the usual right-hand margin would label
      // future hours even though that day has deliberately been excluded.
      for (var j = Math.min(rows.length, params.range.to) - 1; j >= Math.max(0, params.range.from); j--) {
        var coord = store.dataIndexToCoordinate(j);
        if (coord + 25 > right) continue;
        var at = rows[j].timestamp, iso = new Date(at).toISOString();
        var value = iso.slice(5, 10) + ' ' + iso.slice(11, 16);
        var half = labelWidth(value, 10) / 2 + 3;
        if (coord < half || coord + half > right) continue;
        ticks.unshift({coord:coord, value:at, text:value});
        right = coord - half - 14;
      }
      if (ticks.length) return ticks;
    }
    return params.defaultTicks.filter(function (tick) {
      var half = labelWidth(tick.text, 10) / 2 + 2;
      return tick.coord >= half && tick.coord <= width - half;
    });
  } });

  function boot() {
    chart = K.init('chart', {
      locale: 'en-US',
      styles: buildStyles(theme),
      zoomAnchor: 'last_bar',
      layout: {
        barSpaceLimit: { min: 2, max: 40 },
        pane:  { minHeight: 40, dragEnabled: true },
        yAxis: { name: 'normal', position: 'right', inside: false, gap: { top: 0.15, bottom: 0.1 } }
      },
      formatter: {
        formatBigNumber: function (v) {
          var n = Number(v);
          return isFinite(n) ? formatCompact(n) : String(v);
        }
      }
    });
    installArchiveRenderer();
    chart.overrideXAxis({ name: 'tg_time' });
    chart.setDataLoader(dataLoader);
    // The WebView can resize before Compose delivers onSizeChanged. The engine's
    // observer waits a frame, so an index opened during rotation could be fitted
    // to the old width and put the initial cursor before the first sample.
    if (typeof ResizeObserver !== 'undefined') {
      new ResizeObserver(function (entries) {
        if (!chart) return;
        var rect = entries[0].contentRect, size = chart.getSize();
        var width = Math.floor(rect.width), height = Math.floor(rect.height);
        if (width <= 0 || height <= 0) return;
        fitPanes(height);
        if (size.width !== width || size.height !== height) chart.resize();
        fitLayout();
      }).observe(document.getElementById('chart'));
    }
    // The `log` / `auto` pills are a Compose overlay in the canvas' lower-right corner: 8 dp from
    // the edge, ~88 dp wide, i.e. ~40 dp into the plot area past the y-axis. klinecharts lays out
    // in CSS pixels and the page is `initial-scale=1`, so 1 CSS px == 1 dp here — 88 pushes the
    // last bar (and with it the last x-axis tick label) clear of them (D10 / F4-6), measured on
    // the 360 dp emulator.
    chart.setOffsetRightDistance(88);
    chart.setMaxOffsetRightDistance(160);
    // The y-axis width and the pane heights move the plot the drawing strip is placed against;
    // stateNow() only reports them while the strip is up, and unchanged states are not re-sent.
    chart.subscribeAction('onVisibleRangeChange', stateSoon);
    chart.subscribeAction('onPaneDrag', fitLayout);
    note('info', 'chart ready v' + K.version());
    if (hasBridge()) { global.Native.postMessage(JSON.stringify({ action: 'ready', payload: {} })); }
  }

  /* -------------------------------------------------------- public API  */

  var tg = {
    setTheme: setTheme,

    /**
     * Swap symbol and period atomically: only ONE getBars('init') hits the network.
     * Never call setSymbol/setPeriod back to back from Kotlin.
     * sym   = {exchange, ticker, instId, pricePrecision, volumePrecision}
     * p     = {span, unit} — `unit` is KLineChart's `PeriodType` (it calls the field `type`).
     * label = Timeframe.label ('1m' … '1M'). KLineChart's own `{period}` placeholder renders
     *         {span:1,type:'minute'} as a bare "1" (F4-4), so the title template gets our label.
     */
    setMarket: function (sym, p, label, hostGeneration, targetGeneration, samples, windowPage, extend, preview) {
      if (chart === null) { return false; }
      if ((sym.exchange === 'indices') !== Array.isArray(samples)) { return false; }
      if (windowPage && (samples || !Array.isArray(windowPage.bars) || !windowPage.bars.length)) return false;
      drawingsBeforeSwap(sym);                            // before the swap: saves, then removes ours
      setInterest([]);
      nativeHostGeneration = Number(hostGeneration) || 0;
      nativeTargetGeneration = Number(targetGeneration) || 0;
      generation++;
      var wasUtc = !!(indexPoints || datedWindow || extendHistory);
      var hadHistory = extendHistory;
      var wasPreview = archivePreview;
      clearArchive();
      extendHistory = !!extend && !samples && !windowPage;
      archivePreview = !!preview && extendHistory && p.unit === 'day' && p.span === 1;
      archiveInfo = null; archiveFailed = false; archiveOnly = false; archiveNext = false;
      probeBudget = extendHistory ? 2 : 0;
      datedWindow = windowPage || null; earlierEnd = null;
      seek = 0; pageBusy = false; olderAvailable = false; pageFailed = false;
      lastAutomatic = null;
      var oldSymbol = chart.getSymbol(), oldPeriod = chart.getPeriod();
      // Hiding a local archive must also clear its bars while the exchange is offline.
      clearSeriesOnSwap = wasPreview !== archivePreview || hadHistory !== extendHistory || !oldSymbol || !oldPeriod ||
        oldSymbol.exchange !== sym.exchange || oldSymbol.ticker !== sym.ticker ||
        oldSymbol.instId !== sym.instId || oldPeriod.span !== p.span || oldPeriod.type !== p.unit;
      var wasIndex = !!indexPoints;
      indexPoints = samples || null;
      indexFit = null;
      dailyIndex = !!indexPoints && indexPoints[0].open == null;
      if (wasIndex || indexPoints) {
        // Old panes must not run even briefly over a series with different inputs.
        applyIndicators([]);
        panelSignature = '';
        if (!wasIndex) { tradingBarSpace = chart.getBarSpace().bar; }
        candleType = dailyIndex ? 'area' : 'candle_solid';
      }
      var utc = !!(indexPoints || datedWindow || extendHistory);
      if (wasUtc !== utc) chart.setTimezone(utc ? 'UTC' : '');
      marketTitle = (sym.displayLabel || '{ticker}') + ' · ' + (label || '{period}') + (utc ? ' · UTC' : '');
      archiveTitle = sym.archiveLabel && extendHistory ? sym.archiveLabel + ' · ' + label + ' · UTC' : null;
      chart.setStyles({ candle: { type: candleType, priceMark: {
        last: { show: true, compareRule: dailyIndex ? 'previous_close' : 'current_open' }
      }, tooltip: {
        title: { template: marketTitle }, legend: { template: candleLegend() }
      } }, indicator: { tooltip: { showRule: 'always' } } });
      loaderMuted = true;
      try {
        chart.setPeriod({ span: p.span, type: p.unit });  // clears only when the target differs
        if (indexPoints) {
          fitIndex((plotArea() || {}).width || Math.max(1, chart.getSize().width - 56));
        } else if (wasIndex && tradingBarSpace !== null) {
          chart.setOffsetRightDistance(88);
          chart.setBarSpace(tradingBarSpace);
          tradingBarSpace = null;
        }
      } finally {
        loaderMuted = false;
        clearSeriesOnSwap = false;
      }
      chart.setSymbol({                                    // fires the real getBars
        exchange: sym.exchange, ticker: sym.ticker, instId: sym.instId,
        pricePrecision: sym.pricePrecision, volumePrecision: sym.volumePrecision
      });
      fitLayout();
      queueScaleReport();
      return true;
    },

    setInterest: setInterest,
    setIndicators: function (spec) {
      applyIndicators(spec);
      fitLayout();
      setTimeout(stateSoon, 50);                     // panes came or went: the plot moved
    },

    setScale: function (mode) {                       // 'log' | 'normal'
      if (chart === null) { return; }
      chart.overrideYAxis({ paneId: CANDLE_PANE, name: (mode === 'log') ? 'tg_price_log' : 'normal' });
      fitLayout();
      if (mode === 'log') {
        chart.getYAxes({ paneId: CANDLE_PANE }).forEach(guardManualLogRange);
      }
      queueScaleReport();
    },

    // The "auto" button: undo a manual y-axis drag, re-enable autoscale.
    // setAutoCalcTickFlag is not in the public d.ts but IS on the prototype in the
    // shipped minified bundle (verified). Fallback below if it ever disappears.
    resetAutoScale: function () {
      if (chart === null) { return; }
      var axes = chart.getYAxes({ paneId: CANDLE_PANE }) || [], i;
      var ok = false;
      for (i = 0; i < axes.length; i++) {
        if (typeof axes[i].setAutoCalcTickFlag === 'function') { axes[i].setAutoCalcTickFlag(true); ok = true; }
      }
      if (!ok) {                                       // documented fallback: force axis recreation
        var cur = (axes[0] && axes[0].name) || 'normal';
        chart.overrideYAxis({ paneId: CANDLE_PANE, name: (cur === 'normal') ? 'tg_normal_alt' : 'normal' });
        chart.overrideYAxis({ paneId: CANDLE_PANE, name: cur });
      }
      chart.resize();                                  // forceBuildYAxisTick: true
      input.layoutChanged();
      queueScaleReport();
    },

    setCandleType: function (type) {                   // 'candle_solid'|'candle_stroke'|'ohlc'|'area'
      candleType = dailyIndex ? 'area' : type;
      if (chart !== null) { chart.setStyles({ candle: { type: candleType } }); }
    },

    onBar: function (bar) {                            // pushed from Kotlin via evaluateJavascript
      if (sub && sub.gen === generation) {
        var before = chart.getDataList().length;
        sub.callback(bar);
        input.layoutChanged(false);  // A new high, low or timestamp can move the preview on screen.
        if (before !== chart.getDataList().length) reportHistory();
      }
    },

    navigateHistory: navigateHistory,
    scrollToRealTime: function () { if (chart !== null) { stopSeek(); chart.scrollToRealTime(200); } },
    resize:           function () {
      if (chart !== null) { chart.resize(); fitLayout(); }   // resize waits a frame (14640)
    },
    dispose:          function () {
      if (chart !== null) { input.clear(); flushEmit(); K.dispose(chart); chart = null; }
    },

    // Drawing tools: see "drawings" above for the arguments and the notices they cause.
    setDrawings:           drawingApi.setDrawings,
    editPoint:             input.editPoint,
    applyPointEdit:        input.applyEdit,
    cancelPointEdit:       input.cancelEdit,
    placePoint:            input.place,
    previousPoint:         input.previous,
    finishWaves:           input.finishWaves,
    undoDrawing:           function () { travel(undo, redo); },
    redoDrawing:           function () { travel(redo, undo); },
    setDraftStyle:         function (id, style) {
      var draft = progress(), s = cleanStyle(style);
      if (!draft || draft.id !== id || !s) return;
      // Override just the appearance. Recreating the overlay would lose the cursor,
      // and passing points to override would finish it. Only onDrawEnd commits history.
      applyStyle(draft, s);
      stateSoon();
    },
    setDrawingStyle:       function (id, style) {
      var o = finishedById(id), s = cleanStyle(style);
      if (!o || !s || o.lock || dr.clickedId !== id) return;
      applyStyle(o, s); changed(); stateSoon();
    },
    startDrawing:          drawingApi.startDrawing,
    cancelDrawing:         drawingApi.cancelDrawing,
    setMagnet:             drawingApi.setMagnet,
    setDrawingsVisible:    drawingApi.setDrawingsVisible,
    removeSelectedDrawing: drawingApi.removeSelectedDrawing,
    toggleSelectedLock:    drawingApi.toggleSelectedLock,
    deselectDrawing:       drawingApi.deselectDrawing,
    clearDrawings:         drawingApi.clearDrawings,
    setDrawingText:        drawingApi.setDrawingText,
    removeDrawing:         drawingApi.removeDrawing
  };

  // Gestures in KLineChart 10.0.3 propose manual bounds in price units. Ignore a drag or
  // zoom that would cross zero on a positive log axis, retaining the last drawable range.
  function guardManualLogRange(axis) {
    if (axis.name !== 'tg_price_log' || axis.manualLogRangeGuarded) { return; }
    var setRange = axis.setRange;
    axis.setRange = function (range) {
      if (!Number.isFinite(range.realFrom) || !Number.isFinite(range.realTo) ||
          !(range.realTo > range.realFrom)) { return; }
      // The engine adds tick intervals to a price in a loop. At extreme manual zoom an
      // interval smaller than one representable increment would never advance that loop.
      if (range.to - range.from <= 32 * Number.EPSILON * Math.max(Math.abs(range.from), Math.abs(range.to))) { return; }
      setRange.call(this, range);
    };
    axis.manualLogRangeGuarded = true;
  }

  function priceToAxis(value) {
    return this.linearPriceRange ? value : Math.log10(value);
  }

  function axisToPrice(value) {
    return this.linearPriceRange ? value : Math.pow(10, value);
  }

  // Only coordinates are logarithmic. Ticks, crosshairs and drawing anchors use prices.
  K.registerYAxis({
    name: 'tg_price_log',
    valueToRealValue: priceToAxis,
    displayValueToRealValue: priceToAxis,
    realValueToValue: axisToPrice,
    realValueToDisplayValue: axisToPrice,
    createRange: function (params) {
      var range = params.defaultRange;
      // Zero and negative candle/indicator values cannot be drawn on a true logarithmic axis.
      this.linearPriceRange = range.from <= 0;
      if (this.linearPriceRange) { return range; }
      var low = Math.log10(range.from), high = Math.log10(range.to);
      var resolution = 32 * Number.EPSILON * Math.max(1, Math.abs(low), Math.abs(high));
      if (high - low < resolution) {
        var symbol = params.chart.getSymbol();
        var tick = Math.pow(10, -(symbol ? symbol.pricePrecision : 4));
        var pad = Math.max(resolution, Math.log1p(Math.min(1, tick / range.to)) / Math.LN10);
        low -= pad;
        high += pad;
      }
      return Object.assign({}, range, { realFrom: low, realTo: high, realRange: high - low });
    },
    minSpan: function (precision) {
      // Positive ranges are already padded above when flat. An absolute price tick cannot
      // be used as a logarithmic distance: it flattens even ordinary high-priced candles.
      return this.linearPriceRange ? Math.pow(10, -precision) : 0;
    }
  });

  // register the alias y-axis used by the resetAutoScale fallback
  K.registerYAxis({ name: 'tg_normal_alt' });

  global.tg = tg;
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else { boot(); }
})(window);
