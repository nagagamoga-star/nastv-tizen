/* NasTV QA module — Samsung Smart TV App Development Checklist compliance.
 * Covers: D-pad focus & navigation, Return/Exit key handling, network &
 * offline error handling. Drop-in: load AFTER app.js in index.html.
 *
 * Design: it never touches app.js internals. It reads the current screen
 * from the DOM, mirrors the browser's virtual selection (.row.sel) into real
 * DOM focus with a MutationObserver, and pre-empts app.js only while one of
 * its own overlays is open (capture-phase keydown listener). All TV APIs
 * are guarded, so the file also loads harmlessly on a PC browser.
 *
 * Optional: expose window.NasTV.reloadCurrent (see qa-integration-guide.md)
 * and Retry-after-reconnect will reload the current folder.
 */
(function () {
  'use strict';

  var K = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, ENTER: 13,
            BACK: 10009, EXIT: 10182, ESC: 27 };

  function $(id) { return document.getElementById(id); }
  function hasTizen() { return !!(window.tizen && window.tizen.application); }

  function exitApp() {
    try {
      if (hasTizen()) { window.tizen.application.getCurrentApplication().exit(); return; }
    } catch (e) {}
    try { window.close(); } catch (e2) {}
  }

  /* Current screen, read from the DOM (no app.js coupling). */
  function getMode() {
    if (document.body.classList.contains('play')) return 'play';
    var b = $('browser');
    if (b && !b.classList.contains('hidden')) return 'browser';
    return 'settings';
  }

  function toast(msg, ms) {
    var t = $('toast');
    if (!t) return;
    t.textContent = msg;
    t.classList.remove('hidden');
    clearTimeout(toast._t);
    toast._t = setTimeout(function () { t.classList.add('hidden'); }, ms || 4000);
  }

  function focusEl(el) {
    if (!el) return;
    try { el.focus({ preventScroll: true }); }
    catch (e) { try { el.focus(); } catch (e2) {} }
  }

  /* ---------------- overlay plumbing: focus trap + focus restore ---------------- */
  var overlayStack = []; /* { el, buttons, idx, prevFocus, onReturn } */

  function currentOverlay() { return overlayStack[overlayStack.length - 1] || null; }

  function focusButton(ov) { focusEl(ov.buttons[ov.idx]); }

  function moveOverlayFocus(ov, dir) {
    /* Clamp: focus stays cleanly on the boundary button, never wraps or vanishes. */
    ov.idx = Math.max(0, Math.min(ov.buttons.length - 1, ov.idx + dir));
    focusButton(ov);
  }

  function openOverlay(el, buttons, initialIdx, onReturn) {
    var ov = { el: el, buttons: buttons, idx: initialIdx || 0,
               prevFocus: document.activeElement, onReturn: onReturn };
    overlayStack.push(ov);
    el.classList.remove('hidden');
    focusButton(ov);
    return ov;
  }

  function closeOverlay(ov) {
    var i = overlayStack.indexOf(ov);
    if (i >= 0) overlayStack.splice(i, 1);
    ov.el.classList.add('hidden');
    if (ov.prevFocus && document.contains(ov.prevFocus)) focusEl(ov.prevFocus);
  }

  function buildOverlay(id, title, msg, labels) {
    var wrap = document.createElement('div');
    wrap.className = 'qa-overlay hidden';
    wrap.id = id;
    var dlg = document.createElement('div');
    dlg.className = 'qa-dialog';
    dlg.setAttribute('role', 'dialog');
    var t = document.createElement('div');
    t.className = 'qa-title';
    t.textContent = title;
    var m = document.createElement('div');
    m.className = 'qa-msg';
    m.textContent = msg;
    var acts = document.createElement('div');
    acts.className = 'qa-actions';
    var btns = labels.map(function (label, i) {
      var b = document.createElement('button');
      b.className = 'qa-btn' + (i === 0 ? ' primary' : '');
      b.type = 'button';
      b.textContent = label;
      acts.appendChild(b);
      return b;
    });
    dlg.appendChild(t);
    dlg.appendChild(m);
    dlg.appendChild(acts);
    wrap.appendChild(dlg);
    document.body.appendChild(wrap);
    return { wrap: wrap, buttons: btns };
  }

  /* ---------------- exit confirmation (Return on the root screen) ---------------- */
  var exitOv = null, exitBuilt = null;
  function showExitConfirm() {
    if (currentOverlay()) return;
    if (!exitBuilt) {
      exitBuilt = buildOverlay('qa-exit', 'Do you want to exit NasTV?',
        'Your playback position is saved.', ['Yes', 'No']);
      exitBuilt.buttons[0].onclick = function () { exitApp(); };
      exitBuilt.buttons[1].onclick = function () { closeOverlay(exitOv); exitOv = null; };
    }
    exitOv = openOverlay(exitBuilt.wrap, exitBuilt.buttons, 0, function () {
      closeOverlay(exitOv); exitOv = null; /* Return = No: close, restore focus */
    });
  }

  /* ---------------- network probe + offline popup ---------------- */
  function readCfg() {
    try { return JSON.parse(window.localStorage.getItem('nastv.cfg') || '{}'); }
    catch (e) { return {}; }
  }

  /* Reachability means the NAS answers, not just "the TV has internet":
   * any HTTP response proves the DLNA server is reachable on the LAN. */
  function probe(cb) {
    var cfg = readCfg();
    if (!cfg.host) { cb(window.navigator.onLine !== false); return; }
    var url = 'http://' + cfg.host + ':' + (cfg.port || '9000') + '/';
    var x = new XMLHttpRequest();
    var done = false;
    function fin(ok) { if (!done) { done = true; cb(ok); } }
    x.timeout = 5000;
    x.onload = function () { fin(true); };
    x.onerror = x.ontimeout = function () { fin(false); };
    try { x.open('GET', url, true); x.send(null); } catch (e) { fin(false); }
  }

  var offOv = null, offBuilt = null;
  function showOffline() {
    if (offOv) return;
    if (!offBuilt) {
      offBuilt = buildOverlay('qa-offline', 'Network connection unavailable.',
        'Please check your internet connection and try again.', ['Retry', 'Exit']);
      offBuilt.buttons[0].onclick = function () { retryConnection(false); };
      offBuilt.buttons[1].onclick = function () { exitApp(); };
    }
    offOv = openOverlay(offBuilt.wrap, offBuilt.buttons, 0, function () {
      retryConnection(true); /* Return re-checks; popup stays open if still offline */
    });
  }

  function hideOffline() {
    if (!offOv) return;
    closeOverlay(offOv);
    offOv = null;
  }

  function retryConnection(fromReturn) {
    probe(function (ok) {
      if (ok) {
        hideOffline();
        toast('Back online.');
        if (window.NasTV && window.NasTV.reloadCurrent) {
          try { window.NasTV.reloadCurrent(); } catch (e) {}
        }
      } else {
        toast(fromReturn ? 'Still offline — check your connection.'
                         : 'Still offline — check your connection.', 4000);
        if (offOv) focusButton(offOv); /* keep focus on Retry */
      }
    });
  }

  window.addEventListener('offline', function () { showOffline(); });
  window.addEventListener('online', function () {
    probe(function (ok) {
      if (!ok) return;
      hideOffline();
      toast('Back online.');
      if (window.NasTV && window.NasTV.reloadCurrent) {
        try { window.NasTV.reloadCurrent(); } catch (e) {}
      }
    });
  });
  try {
    if (window.webapis && window.webapis.network &&
        window.webapis.network.addNetworkStateChangeListener) {
      /* Any network-state callback means "check now"; the probe decides. */
      window.webapis.network.addNetworkStateChangeListener(function () {
        probe(function (ok) { if (ok) hideOffline(); else showOffline(); });
      });
    }
  } catch (e) {}

  /* ---------------- focus mirroring ---------------- */
  function mirrorBrowserFocus() {
    if (currentOverlay()) return; /* never steal focus from an open overlay */
    if (getMode() !== 'browser') return;
    var sel = document.querySelector('#list .row.sel');
    if (!sel) return;
    var rows = document.querySelectorAll('#list .row');
    for (var i = 0; i < rows.length; i++) {
      rows[i].tabIndex = (rows[i] === sel) ? 0 : -1; /* roving tabindex */
    }
    var ae = document.activeElement;
    if (!ae || ae === document.body || (ae.closest && ae.closest('#list'))) {
      focusEl(sel); /* app.js owns the selection; we mirror it into DOM focus */
    }
  }

  function initObservers() {
    var list = $('list');
    if (list && window.MutationObserver) {
      new MutationObserver(function () { mirrorBrowserFocus(); })
        .observe(list, { childList: true, subtree: true });
    }
    var osd = $('osd');
    if (osd) {
      osd.tabIndex = -1; /* play mode has no buttons; the OSD is the focus anchor */
      if (window.MutationObserver) {
        new MutationObserver(function () {
          if (getMode() === 'play' && !osd.classList.contains('hidden') && !currentOverlay()) {
            focusEl(osd);
          }
        }).observe(osd, { attributes: true, attributeFilter: ['class'] });
      }
    }
  }

  /* ---------------- key handling (capture phase: pre-empts app.js) ---------------- */
  document.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    var ov = currentOverlay();
    if (ov) {
      if (k === K.LEFT) { moveOverlayFocus(ov, -1); }
      else if (k === K.RIGHT) { moveOverlayFocus(ov, 1); }
      else if (k === K.UP || k === K.DOWN) { /* stay on the boundary button */ }
      else if (k === K.ENTER) { var b = ov.buttons[ov.idx]; if (b) b.click(); }
      else if (k === K.BACK || k === K.ESC) { if (ov.onReturn) ov.onReturn(); }
      else if (k === K.EXIT) { exitApp(); }
      else { return; } /* unhandled keys fall through untouched */
      e.preventDefault();
      e.stopPropagation();
      return;
    }
    if (k === K.EXIT) { exitApp(); e.preventDefault(); e.stopPropagation(); return; }
    if (k === K.BACK && getMode() === 'settings') {
      /* Root screen: exit confirmation instead of app.js's immediate exit. */
      showExitConfirm();
      e.preventDefault();
      e.stopPropagation();
      return;
    }
    /* Browser/play BACK, arrows and Enter pass through to app.js untouched. */
  }, true);

  /* ---------------- init ---------------- */
  function init() {
    try {
      if (window.tizen && window.tizen.tvinputdevice) {
        window.tizen.tvinputdevice.registerKey('Exit'); /* Exit is OS-intercepted unless registered */
      }
    } catch (e) {}
    initObservers();
    if (window.navigator.onLine === false) {
      setTimeout(showOffline, 400); /* let the settings screen paint first */
    }
  }

  window.NasTVQA = { showOffline: showOffline, hideOffline: hideOffline, version: '1.0.0' };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
