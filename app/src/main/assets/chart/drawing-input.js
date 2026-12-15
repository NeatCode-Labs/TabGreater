/* Touch adapter for the bundled chart. Route step tools through its own overlay events so
   snapping, log transforms, rays, constrained shapes and indicator coordinates stay identical. */
(function (global) {
  'use strict';
  global.tgDrawingInput = function (host) {
    var aim = null, edit = null, track = null, precise = true, raised = false, frame = 0, layoutFrame = 0;
    var pane = 'candle_pane';
    var radius = 24;
    function clamp(v, max) { return Math.min(max - 1, Math.max(0, v)); }
    function local(t) {
      var rect = document.getElementById('chart').getBoundingClientRect(), area = host.plot();
      return { x: t.clientX - rect.left - area.left, y: t.clientY - rect.top - area.top };
    }
    function point(x, y) {
      var area = host.plot();
      return { x: clamp(x, area.width), y: clamp(y, area.height) };
    }
    function widgetEvent(type, p) {
      var widget = host.chart().getDrawPaneById(pane).getMainWidget();
      widget.dispatchEvent(type, { x: p.x, y: p.y, pageX: p.x, pageY: p.y, preventDefault: function () {} });
    }
    function pixel(p) {
      return host.chart().convertToPixel({ timestamp: p.timestamp, value: p.value }, { paneId: pane });
    }
    // The renderer rounds convertToPixel(). A price label is computed back from the
    // cursor's y, so keep its fractional position on both linear and log scales.
    function cursorPixel(anchor) {
      var chart = host.chart(), axis = chart.getYAxes({ paneId: pane })[0];
      var p = chart.convertToPixel({ timestamp: anchor.timestamp }, { paneId: pane });
      var range = axis.getRange(), value = axis.valueToRealValue(anchor.value, { range: range });
      var rate = (value - range.realFrom) / range.realRange;
      p.y = (axis.reverse ? rate : 1 - rate) * axis.getBounding().height;
      return Number.isFinite(p.y) ? p : pixel(anchor);
    }
    function raiseIfNeeded(p) {
      var area = host.plot();
      var next = !!(p && area && p.y > area.height - 65 && area.height > host.legend(area.width) + 115);
      if (next !== raised) { raised = next; host.state(); }
    }
    function cross(p) {
      var chart = host.chart();
      chart.getChartStore().setCrosshair(p ? { paneId: pane, x: p.x, y: p.y } : undefined);
      chart.updatePane(1);
      raiseIfNeeded(p);
    }
    function preview() {
      if (edit) { showEdit(); return; }
      var tool = host.progress();
      if (!tool || !aim || tool.id !== aim.id || !host.plot()) return;
      var p = point(aim.x, aim.y);
      widgetEvent('mouseMoveEvent', p);
      var anchor = tool.points[tool.currentStep - 1];
      if (anchor) cross(cursorPixel(anchor));
    }
    function queuePreview() {
      if ((!aim && !edit) || frame) return;
      frame = requestAnimationFrame(function () { frame = 0; preview(); });
    }
    // Resizing and changing the price scale move the canvas under a stationary cursor.
    // Only an actual gesture should turn screen coordinates into a new market point.
    function showAim(allowScroll) {
      var tool = aim && host.progress(), area = host.plot();
      if (!tool || tool.id !== aim.id || !area) return;
      // Immediately after placing a point there is no preview for the next step yet.
      var anchor = tool.points[tool.currentStep - 1] || tool.points[tool.currentStep - 2];
      if (!anchor) return;
      var p = cursorPixel(anchor);
      if (allowScroll && (p.x < 0 || p.x >= area.width)) {
        host.chart().scrollByDistance(area.width / 2 - p.x);
        p = cursorPixel(anchor);
        // Scrolling can recalculate the visible price range on the next frame.
        layoutChanged(false);
      }
      if (!allowScroll) {
        var cursor = host.chart().getChartStore().getCrosshair();
        if (cursor.paneId === pane && cursor.x === p.x && cursor.y === p.y) return;
      }
      aim.x = p.x;
      aim.y = p.y;
      cross(visible(p) ? p : null);
    }
    function layoutChanged(allowScroll) {
      if (!aim && !edit) return;
      // A real resize takes priority over an ordinary live price update.
      if (layoutFrame && allowScroll === false) return;
      if (layoutFrame) cancelAnimationFrame(layoutFrame);
      layoutFrame = requestAnimationFrame(function () {
        layoutFrame = 0;
        if (frame || !host.chart() || (track && allowScroll === false)) return;
        if (edit) showEdit();
        else if (aim) showAim(allowScroll !== false);
      });
    }
    function clear() {
      if (frame) { cancelAnimationFrame(frame); frame = 0; }
      if (layoutFrame) { cancelAnimationFrame(layoutFrame); layoutFrame = 0; }
      if (edit) endEdit(false);
      if (track && track.handle) finishHandle(true);
      track = null;
      tap = null;
      if (aim && host.chart()) cross(null);
      aim = null;
      raiseIfNeeded(null);
    }
    // The pinned renderer can continue an inertial pan after a fast drag. Our
    // captured touches bypass the touch start that normally stops that animation.
    function stopFling() {
      var chart = host.chart(), events = chart && chart._chartEvent;
      var animation = events && events._flingScrollAnimation;
      if (animation && typeof animation.cancel === 'function') {
        animation.cancel();
        events._flingScrollAnimation = null;
      }
    }
    function start(useCrosshair) {
      clear();
      stopFling();
      var tool = host.progress(), area = host.plot();
      precise = useCrosshair === true;
      if (!tool || !area || tool.isContinuousDrawingMode() || !precise) return;
      aim = { id: tool.id, x: area.width * 0.48, y: area.height * 0.45 };
      preview();
    }
    function place(p) {
      var tool = host.progress();
      if (!tool || !p || tool.isContinuousDrawingMode()) return;
      if (aim) {
        // Flush a last drag that arrived just before the check mark. A second click at
        // rounded screen coordinates would re-snap the price after a zoom or resize.
        if (frame) { cancelAnimationFrame(frame); frame = 0; preview(); }
        var previousAnchor = tool.points[tool.currentStep-2], currentAnchor = tool.points[tool.currentStep-1];
        if (!currentAnchor) return;
        if (previousAnchor) {
          var a = pixel(previousAnchor), b = pixel(currentAnchor);
          if (a.x === b.x && Math.abs(a.y - b.y) < 0.5) return;
        }
        // The preview has already run the renderer's snapping and tool constraints.
        // Advance that exact point using the same completion path as OverlayView.
        var chart = host.chart(), store = chart.getChartStore();
        if (tool.isStart()) store.updateProgressOverlayInfo(pane, true);
        tool.nextStep();
        if (!tool.isDrawing()) {
          store.progressOverlayComplete();
          tool.onDrawEnd({ chart: chart, overlay: tool });
        }
      } else {
        widgetEvent('mouseClickEvent', point(p.x, p.y));
      }
      if (!tool.isDrawing()) {
        aim = null;
        host.deselect();
        cross(null);
      } else if (aim) {
        // Keep the sight exactly where the user left it. The next movement previews the next point.
        host.chart().updatePane(1);
      }
      host.state();
    }
    function finishWaves() {
      var tool = host.progress();
      if (!tool || tool.name !== 'anyWaves' || tool.currentStep < 3) return;
      tool.points.length = tool.currentStep - 1;
      widgetEvent('mouseDoubleClickEvent', aim || {x: 0, y: 0});
      clear();
      host.deselect();
      host.state();
    }
    function previous() {
      var tool = host.progress();
      if (!tool || tool.currentStep < 2 || tool.isContinuousDrawingMode()) return;
      if (frame) { cancelAnimationFrame(frame); frame = 0; }
      tool.currentStep--;
      tool.points.length = aim ? tool.currentStep : tool.currentStep - 1;
      if (aim) showAim(true);
      host.chart().updatePane(1);
      host.state();
    }
    // A precise edit is a single transaction. Its preview can span multiple drags and points.
    // Confirmation, cancellation and serialisation must not depend on a finger still being down.
    function copyPoints(o) { return o.points.map(function (p) { return Object.assign({}, p); }); }
    function editable(o) {
      return !!(o && o.visible && !o.lock && !o.isContinuousDrawingMode() && o.needDefaultPointFigure);
    }
    function visible(p) {
      var area = host.plot();
      return area && p && p.x >= 0 && p.x < area.width && p.y >= 0 && p.y < area.height;
    }
    function showEdit() {
      if (!edit || !host.chart() || !host.plot()) return;
      var p = cursorPixel(edit.o.points[edit.index]);
      // Do not change any prices when zooming or moving the chart.
      cross(visible(p) ? p : null);
    }
    function beginEdit(index) {
      var o = host.selected(), area = host.plot();
      if (!editable(o) || !area || host.progress() || (edit && edit.o !== o)) return;
      if (index === -1) index = Math.max(0, o.points.findIndex(function (p) { return visible(pixel(p)); }));
      if (!Number.isInteger(index) || index < 0 || index >= o.points.length) return;
      stopFling();
      if (!edit) edit = { o: o, before: copyPoints(o) };
      edit.index = index;
      var p = pixel(o.points[index]);
      if (p && (p.x < 0 || p.x >= area.width)) {
        host.chart().scrollByDistance(area.width / 2 - p.x);
      }
      showEdit();
      host.state();
    }
    function endEdit(save) {
      if (!edit) return;
      var e = edit;
      edit = null;
      track = null;
      if (!save) e.o.points = e.before;
      cross(null);
      host.deselect();
      if (save && e.o.points.some(function (p, i) {
        return p.timestamp !== e.before[i].timestamp || p.value !== e.before[i].value;
      })) host.changed();
      host.state();
    }
    function pressed(o, index) {
      host.chart().getChartStore().setPressedOverlayInfo({
        paneId: pane, overlay: o, figureType: 'point', figureIndex: index,
        figure: { type: 'circle', key: 'point_' + index, attrs: {} }
      });
    }
    function moveEdit(p) {
      if (!edit || edit.o !== host.selected() || edit.o.lock) return;
      pressed(edit.o, edit.index);
      try {
        widgetEvent('pressedMouseMoveEvent', p);
      } finally {
        // A preview never sends mouseUpEvent (which would persist on every finger lift).
        host.chart().getChartStore().setPressedOverlayInfo({
          paneId: pane, overlay: null, figureType: 'none', figureIndex: -1, figure: null
        });
      }
      showEdit();
    }
    function restoreGesture() {
      if (edit && track.saved) { edit.o.points = track.saved; showEdit(); }
      if (track.handle && !edit) finishHandle(true);
      if (aim && track.from) { aim.x = track.from.x; aim.y = track.from.y; preview(); }
    }
    function nearest(p) {
      var o = host.selected();
      if (!editable(o)) return null;
      var best = null, distance = radius, area = host.plot();
      o.points.forEach(function (pt, i) {
        var c = pixel(pt);
        if (!c || c.x < 0 || c.x >= area.width || c.y < 0 || c.y >= area.height) return;
        var d = Math.hypot(c.x - p.x, c.y - p.y);
        if (d < distance) { distance = d; best = { o: o, index: i, at: c }; }
      });
      return best;
    }
    function moveHandle(p) {
      var h = track.handle;
      if (h.o.lock || h.o !== host.selected()) return;
      if (!h.saved) {
        h.saved = copyPoints(h.o);
        pressed(h.o, h.index);
      }
      widgetEvent('pressedMouseMoveEvent', point(h.at.x + p.x - track.start.x, h.at.y + p.y - track.start.y));
      cross(cursorPixel(h.o.points[h.index]));
    }
    function finishHandle(cancel) {
      var h = track.handle;
      if (!h || !h.saved) return;
      if (cancel) h.o.points = h.saved;
      widgetEvent('mouseUpEvent', h.at);
      cross(null);
      h.saved = null;
    }
    function pair(touches) {
      var a = local(touches[0]), b = local(touches[1]);
      return { x: (a.x+b.x)/2, y: (a.y+b.y)/2, distance: Math.max(1, Math.hypot(a.x-b.x, a.y-b.y)) };
    }
    function navigate(touches) {
      var next = pair(touches), prev = track.pair, chart = host.chart();
      if (prev) {
        chart.zoomAtCoordinate(next.distance/prev.distance, next);
        chart.scrollByDistance(next.x-prev.x);
        queuePreview();
      }
      track.pair = next;
    }
    // The engine merges rapid consecutive taps even if they land far apart. Give a
    // selected object one ordinary hit test if the second tap left it selected.
    // The native handler still owns the entire drag, pinch or long press.
    var tap = null, lastTap = 0;
    function observeTap(type, ts) {
      if (!tap) return;
      var t = tap;
      if (type === 'touchmove' && ts.length === 1) {
        var p = local(ts[0]);
        if (Math.hypot(p.x-t.p.x,p.y-t.p.y) >= 5) tap = null;
        return;
      }
      tap = null;
      if (type !== 'touchend' || ts.length || performance.now()-t.time > 400) return;
      var repeat = t.time - lastTap < 550;
      lastTap = performance.now();
      if (!t.o && !repeat) return;
      setTimeout(function () {
        if (!host.chart() || edit || track || host.progress() || host.selected() !== t.o) return;
        if (visible(t.p)) {
          widgetEvent('mouseClickEvent', t.p);
          if (host.selected()) cross(null);
        } else if (t.o) { host.deselect(); cross(null); host.state(); }
      }, 0);
    }
    function touch(e) {
      if (!host.chart() || !host.plot()) return;
      var ts = e.touches, type = e.type;
      observeTap(type, ts);
      if (type === 'touchstart' && ts.length === 1) {
        track = null;
        var tool = host.progress();
        if (tool && tool.isContinuousDrawingMode()) return;
        if (!tool && !host.hasDrawings()) return;
        var p = local(ts[0]), inside = visible(p);
        var handle = tool || !inside ? null : nearest(p);
        if (!tool && !handle && !edit) {
          tap = { o: host.selected(), p: p, time: performance.now() };
          return;
        }
        // A precision drag is relative. The user can keep the finger below the chart,
        // over an indicator or an axis, while the point itself stays in the price pane.
        if (!inside && !edit && !aim) return;
        stopFling();
        var origin = edit ? pixel(edit.o.points[edit.index]) : aim;
        track = { start: p, handle: handle, moved: false, multi: false,
          from: origin && point(origin.x, origin.y), saved: edit && copyPoints(edit.o) };
      }
      if (!track) return;
      // This adapter owns the complete sequence including cancel. Never replay a lift as a tap.
      e.stopImmediatePropagation();
      if (e.cancelable) e.preventDefault();
      if (type === 'touchcancel') {
        restoreGesture();
        track = null;
      } else if (ts.length > 1) {
        if (!track.multi) { restoreGesture(); track.multi = true; }
        navigate(ts);
      } else if (type === 'touchend' && ts.length === 0) {
        var last = track;
        if (track.handle && !edit) finishHandle(false);
        track = null;
        if (!last.multi && !last.moved) {
          if (last.handle && (!edit || edit.index !== last.handle.index)) beginEdit(last.handle.index);
          else if (edit) endEdit(true);
          else place(aim || last.start);
        }
      } else if (!track.multi && type === 'touchmove' && ts.length === 1) {
        var now = local(ts[0]), dx = now.x-track.start.x, dy = now.y-track.start.y;
        if (!track.moved && Math.hypot(dx, dy) < 5) return;
        track.moved = true;
        if (edit) {
          moveEdit(point(track.from.x+dx, track.from.y+dy));
        } else if (track.handle) {
          moveHandle(now);
        } else if (precise && aim) {
          var pos = point(track.from.x+dx, track.from.y+dy);
          aim.x = pos.x; aim.y = pos.y;
          queuePreview();
        } else {
          host.chart().scrollByDistance(now.x-(track.lastX == null ? track.start.x : track.lastX));
          track.lastX = now.x;
        }
      }
    }
    ['touchstart','touchmove','touchend','touchcancel'].forEach(function (name) {
      global.addEventListener(name, touch, { capture: true, passive: false });
    });
    return { start: start, clear: clear, preview: queuePreview, layoutChanged: layoutChanged, previous: previous,
      place: function () { place(aim); }, finishWaves: finishWaves,
      stopFling: stopFling, editPoint: beginEdit, applyEdit: function () { endEdit(true); }, cancelEdit: function () { endEdit(false); },
      pointCount: function (o) { return editable(o) ? o.points.length : 0; },
      editingPoint: function () { return edit ? edit.index : -1; },
      savedPoints: function (o) { return edit && edit.o === o ? edit.before : o.points; },
      precise: function () { return !!(aim || edit); }, raised: function () { return raised; } };
  };
})(window);
