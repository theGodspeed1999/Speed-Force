// Speed Force, multiple download mode: a tab opened in the background believes you are looking at it, so
// "wait 15 seconds" pages keep counting while you stay where you are. Used only for such background tabs.
(function () {
  if (window.__vgAwake) return;
  window.__vgAwake = 1;
  var fake = { hidden: false, webkitHidden: false, visibilityState: 'visible', webkitVisibilityState: 'visible' };
  Object.keys(fake).forEach(function (k) {
    try { Object.defineProperty(Document.prototype, k, { get: function () { return fake[k]; }, configurable: true }); } catch (e) {}
  });
  try { Document.prototype.hasFocus = function () { return true; }; } catch (e) {}
  // the page is not told that it lost the screen
  ['visibilitychange', 'webkitvisibilitychange', 'blur', 'pagehide', 'freeze'].forEach(function (type) {
    [window, document].forEach(function (target) {
      target.addEventListener(type, function (e) { if (e.target === window || e.target === document) e.stopImmediatePropagation(); }, true);
    });
  });
  // a hidden page gets no animation frames: a timer stands in, so countdowns drawn that way still move
  var raf = window.requestAnimationFrame, caf = window.cancelAnimationFrame, next = 1, waiting = {};
  if (raf) {
    window.requestAnimationFrame = function (cb) {
      var id = next++, done = false;
      function run(t) {
        if (done || !waiting[id]) return;
        done = true;
        clearTimeout(waiting[id].timer);
        delete waiting[id];
        cb(t || performance.now());
      }
      waiting[id] = { timer: setTimeout(run, 120) };
      waiting[id].frame = raf.call(window, run);
      return id;
    };
    window.cancelAnimationFrame = function (id) {
      var w = waiting[id];
      if (!w) return;
      clearTimeout(w.timer);
      if (caf) caf.call(window, w.frame);
      delete waiting[id];
    };
  }
})();
